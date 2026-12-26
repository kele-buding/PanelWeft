package org.panelweft.app;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.app.EvidenceDelivery.Phase.*;
import static org.panelweft.core.Results.fail;

/** Real commands and SQLite, with a manually drained UI queue to reproduce the delivery race. */
class CorrectionFlowTest {
    @TempDir Path root;
    private final BlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
    private ProjectRuntime runtime;
    private Session session;
    private Ref output;

    @BeforeEach void open() {
        runtime = new ProjectRuntime(root.resolve("索引"), List.of());
        var project = new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                root.resolve("引用"), "引用更正", null);
        ok(runtime.create(project));
        session = ok(runtime.open(null, project.id(), project.directory())).session();
        output = text(Kind.SCRIPT, null, "脚本", "第一幕");
    }

    @AfterEach void close() { runtime.close(); }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private Ref text(Kind kind, Ref prior, String name, String body) {
        var write = new Write(session, new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 1), null);
        var edit = new AssetEdit(kind, prior, prior == null ? null : 0L, name,
                new TextContent(body, "", ""), List.of(), null, null, null);
        var receipt = ok(runtime.commands().save(write, edit));
        ok(runtime.acknowledge(runtime.session(), receipt.key(), Status.OK));
        return receipt.versions().getFirst().saved();
    }

    private void step() throws InterruptedException {
        var task = ui.poll(5, TimeUnit.SECONDS);
        assertNotNull(task, "Expected an outstanding UI callback");
        task.run();
    }

    private void until(EvidenceDelivery flow, EvidenceDelivery.Phase phase) throws InterruptedException {
        for (int i = 0; i < 10 && flow.phase() != phase; i++) step();
        assertEquals(phase, flow.phase());
    }

    @Test void displayedFailureStaysLockedThroughAckFailureAndOnlyThenAllowsANewCommand() throws Exception {
        var attempts = new AtomicInteger();
        var port = (ProjectService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ProjectService.class}, (proxy, method, args) -> {
                    if (method.getName().equals("acknowledge") && attempts.incrementAndGet() == 1) {
                        return CompletableFuture.completedFuture(fail(Code.PERSISTENCE_ERROR));
                    }
                    return method.invoke(runtime, args);
                });
        var flow = new EvidenceDelivery(session, port, runtime.commands(), ui::add, () -> true, ignored -> {});
        var writes = new ArrayList<OperationId>();
        var shown = new ArrayList<Result<Receipt>>();
        Function<Write, CompletionStage<Result<Receipt>>> submit = w -> {
            writes.add(w.id());
            return runtime.dependencies().correct(w, output, 0, List.of(), " ");
        };
        assertTrue(flow.submit(Action.CORRECT, submit, shown::add));
        assertEquals(SUBMITTING, flow.phase());
        assertFalse(flow.submit(Action.CORRECT, submit, shown::add));
        until(flow, ACKNOWLEDGING);
        assertEquals(Code.INVALID_ARGUMENT, shown.getFirst().problem().code());
        assertFalse(flow.submit(Action.CORRECT, submit, shown::add));
        until(flow, ACK_FAILED);
        assertTrue(flow.busy());
        assertFalse(flow.submit(Action.CORRECT, submit, shown::add));
        assertEquals(1, ok(runtime.pending(runtime.session())).size());
        flow.retry();
        flow.retry();
        until(flow, IDLE);
        assertTrue(ok(runtime.pending(runtime.session())).isEmpty());
        assertEquals(1, writes.size());
        assertEquals(1, shown.size());
        assertEquals(2, attempts.get());
        assertTrue(flow.submit(Action.CORRECT, submit, shown::add));
        until(flow, IDLE);
        assertNotEquals(writes.getFirst(), writes.getLast());
        assertEquals(2, shown.size());
    }

    @Test void lostReplyUsesOriginalKeyAndCannotSubmitDuringLookup() throws Exception {
        var flow = new EvidenceDelivery(session, runtime.projects(), runtime.commands(), ui::add, () -> true, p -> {});
        var shown = new ArrayList<Result<Receipt>>();
        var submitted = new ArrayList<OperationId>();
        assertTrue(flow.submit(Action.CORRECT, w -> {
            submitted.add(w.id());
            return runtime.dependencies().correct(w, output, 0, List.of(), "已核实")
                    .thenApply(receipt -> fail(Code.PENDING));
        }, shown::add));
        until(flow, UNKNOWN);
        assertTrue(shown.isEmpty());
        flow.retry();
        assertEquals(CHECKING, flow.phase());
        assertFalse(flow.submit(Action.CORRECT, w -> Assertions.fail("resubmitted"), shown::add));
        until(flow, IDLE);
        assertEquals(1, submitted.size());
        assertEquals(1, shown.size());
        assertEquals(submitted.getFirst(), shown.getFirst().value().key().id());
        assertTrue(ok(runtime.pending(runtime.session())).isEmpty());
    }

    private <T> List<T> twoPages(Function<Window, CompletionStage<Result<Batch<T>>>> fetch) throws Exception {
        var rows = new ArrayList<T>();
        var pages = new EvidencePages<T>(session, runtime::session, ui::add, runtime.display()::captions, busy -> {});
        for (boolean first : List.of(true, false)) {
            pages.read(first, fetch, list -> Set.of(), (batch, labels) -> rows.addAll(batch.items()),
                    code -> Assertions.fail(code.name()));
            step();
            assertEquals(first, pages.more());
            assertEquals(first ? 40 : 41, rows.size());
        }
        return rows;
    }

    @Test void secondAssetPageAndSecondVersionPageAllowAnExactHistoricalCorrection() throws Exception {
        for (int i = 0; i < 40; i++) text(Kind.CHARACTER, null, "角色 " + i, "配角");
        var first = text(Kind.CHARACTER, null, "角色 Z", "初稿");
        var current = first;
        for (int i = 0; i < 40; i++) current = text(Kind.CHARACTER, current, "角色 Z", "修订 " + i);
        var filter = new Filter(null, "角色", Purpose.TRACE, true);
        List<Summary> assets = twoPages(w -> runtime.queries().search(w, filter));
        var role = assets.getLast();
        assertEquals(current, role.current());
        List<VersionInfo> versions = twoPages(w -> runtime.queries().versions(w, role.id(), Purpose.TRACE));
        assertEquals(1, versions.getLast().versionNumber());
        assertTrue(versions.getLast().ability().selectable());
        var original = new Link(versions.getLast().ref(), Use.CHARACTER, "主角", null, null, null);
        var write = new Write(session, new OperationId(randomUUID()), null, null, null);
        ok(runtime.dependencies().correct(write, output, 0, List.of(original), "确认第一版角色"));
        var detail = ok(runtime.queries().detail(new Query(session, randomUUID()), output));
        assertEquals(first, detail.effective().getFirst().input());
        assertNotEquals(current, first);
    }
}
