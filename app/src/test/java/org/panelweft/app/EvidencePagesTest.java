package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;
import org.panelweft.core.Results;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class EvidencePagesTest {
    @TempDir Path home;
    private Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private final List<Code> errors = new ArrayList<>();
    private final Ref captionRef = new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()));
    private boolean listDisabled;
    private boolean pathsDisabled;

    private static <T> T value(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private Write write() {
        return new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 0), null);
    }

    private Ref actor(ProjectRuntime runtime, Ref base, String body) {
        var edit = new AssetEdit(Kind.CHARACTER, base, base == null ? null : 0L, "林遥",
                new TextContent(body, "", ""), List.of(), null, null, null);
        return value(runtime.commands().save(write(), edit)).versions().getFirst().saved();
    }

    private void seed(ProjectRuntime runtime) {
        var project = home.resolve("站台");
        value(runtime.create(new CreateProject(session.project(), new OperationId(randomUUID()), project, "站台", null)));
        session = value(runtime.open(null, null, project)).session();
        var role = actor(runtime, null, "圆形");
        var shots = new ArrayList<ShotMember>();
        for (int i = 0; i < 45; i++) {
            var inputs = new ArrayList<Link>();
            for (int j = 0; j < 42; j++) inputs.add(new Link(role, Use.CHARACTER, "位置" + j, null, null, null));
            var edit = new AssetEdit(Kind.SHOT, null, null, "镜头" + i, new TextContent("场景", "", ""),
                    inputs, null, null, null);
            shots.add(new ShotMember(new DraftId(randomUUID()), null, null, edit));
        }
        value(runtime.structures().saveShots(write(), new ShotOrder(0, shots, List.of(), null)));
        assertEquals(45, value(runtime.commands().save(write(), new AssetEdit(Kind.CHARACTER, role, 0L, "林遥",
                new TextContent("菱形", "", ""), List.of(), null, null, null))).affected());
    }

    private static <T> CompletionStage<Result<T>> ready(T value) {
        return CompletableFuture.completedFuture(Results.ok(value));
    }

    @Test void realSecondPageCanArriveWhileTheSecondIssueIsShowingItsOwnSecondPage() {
        try (var runtime = new ProjectRuntime(home.resolve("索引"), List.of())) {
            seed(runtime);
            // Delay only delivery. All batches, evidence and captions come from the temporary SQLite project.
            BiFunction<Query, Set<Ref>, CompletionStage<Result<Map<Ref, Caption>>>> names =
                    (q, refs) -> ready(value(runtime.display().captions(q, refs)));
            var impacts = new EvidencePages<Impact>(session, runtime::session, Runnable::run, names,
                    disabled -> listDisabled = disabled);
            var paths = new EvidencePages<Trace>(session, runtime::session, Runnable::run, names,
                    disabled -> pathsDisabled = disabled);
            var issues = new ArrayList<Issue>();
            var traces = new ArrayList<Trace>();
            BiConsumer<Batch<Impact>, Map<Ref, Caption>> show = (batch, labels) ->
                    batch.items().forEach(row -> issues.addAll(row.causes()));
            BiConsumer<Batch<Trace>, Map<Ref, Caption>> detail = (batch, labels) -> traces.addAll(batch.items());
            var api = runtime.dependencies();
            impacts.read(true, w -> ready(value(api.impacts(w, null))), rows -> Set.of(rows.getFirst().output()),
                    show, errors::add);
            assertEquals(40, issues.size());
            assertFalse(listDisabled);
            var first = issues.getFirst();
            var second = issues.get(1);
            var listDelay = new CompletableFuture<Void>();
            impacts.read(false, w -> {
                var data = value(api.impacts(w, null));
                return listDelay.thenApply(ignored -> Results.ok(data));
            }, rows -> Set.of(rows.getFirst().output()), show, errors::add);
            assertTrue(listDisabled);
            var old = new CompletableFuture<Void>();
            paths.read(true, w -> {
                var data = value(api.paths(w, first.id()));
                return old.thenApply(ignored -> Results.ok(data)).minimalCompletionStage();
            }, EvidenceTab::references, detail, errors::add);
            paths.read(true, w -> ready(value(api.paths(w, second.id()))), EvidenceTab::references, detail, errors::add);
            assertEquals(40, traces.size());
            assertFalse(pathsDisabled);
            assertTrue(listDisabled);
            paths.read(false, w -> ready(value(api.paths(w, second.id()))), EvidenceTab::references, detail, errors::add);
            assertTrue(pathsDisabled);
            old.complete(null);
            listDelay.complete(null);
            assertEquals(45, issues.size());
            assertEquals(45, issues.stream().map(Issue::id).distinct().count());
            assertTrue(listDisabled);
            assertEquals(42, traces.size());
            assertTrue(traces.stream().allMatch(t -> t.path().getFirst().output().equals(second.output())));
            assertTrue(errors.isEmpty());
        }
    }

    @Test void failedCancelledAndStaleBatchesCanRetryWithoutSkippingCaptionsOrDoubleAppending() {
        var names = new ArrayDeque<CompletableFuture<Result<Map<Ref, Caption>>>>();
        var pages = new EvidencePages<Integer>(session, () -> Optional.of(session), Runnable::run,
                (q, refs) -> names.remove(), disabled -> listDisabled = disabled);
        var seen = new ArrayList<Integer>();
        BiConsumer<Batch<Integer>, Map<Ref, Caption>> show = (batch, labels) -> seen.addAll(batch.items());
        Function<List<Integer>, Set<Ref>> refs = ignored -> Set.of(captionRef);
        Function<Window, CompletionStage<Result<Batch<Integer>>>> data = w -> ready(new Batch<>(w.query(),
                List.of(w.offset()), w.offset() == 0 ? 40 : null, 2));
        names.add(CompletableFuture.completedFuture(Results.ok(Map.of())));
        pages.read(true, data, refs, show, errors::add);
        assertFalse(listDisabled);
        names.add(CompletableFuture.completedFuture(Results.fail(Code.PERSISTENCE_ERROR)));
        pages.read(false, data, refs, show, errors::add);
        assertFalse(listDisabled);
        assertEquals(List.of(0), seen);
        var cancelled = new CompletableFuture<Result<Batch<Integer>>>();
        pages.read(false, w -> cancelled, refs, show, errors::add);
        assertTrue(listDisabled);
        cancelled.cancel(false);
        assertFalse(listDisabled);
        pages.read(false, w -> CompletableFuture.failedFuture(new IllegalStateException()), refs, show, errors::add);
        assertFalse(listDisabled);
        names.add(CompletableFuture.completedFuture(Results.ok(Map.of())));
        pages.read(false, data, refs, show, errors::add);
        assertEquals(List.of(0, 40), seen);
        assertTrue(listDisabled);
        pages.read(true, w -> CompletableFuture.completedFuture(Results.fail(Code.STALE_QUERY)), refs, show, errors::add);
        assertTrue(pages.stale());
        assertFalse(listDisabled);
        seen.clear();
        names.add(CompletableFuture.completedFuture(Results.ok(Map.of())));
        pages.read(pages.stale(), data, refs, show, errors::add);
        assertEquals(List.of(0), seen);
        assertEquals(List.of(Code.PERSISTENCE_ERROR, Code.CANCELLED, Code.PERSISTENCE_ERROR, Code.STALE_QUERY), errors);
    }

    @Test void replacementCloseAndProjectSwitchInvalidateEvenQueuedDataAndCaptions() {
        var ui = new ArrayDeque<Runnable>();
        var pages = new EvidencePages<Integer>(session, () -> Optional.of(session), ui::add,
                (q, refs) -> ready(Map.of()), disabled -> listDisabled = disabled);
        var seen = new ArrayList<Integer>();
        IntConsumer read = value -> pages.read(true, w -> ready(new Batch<>(w.query(), List.of(value), null, 1)),
                ignored -> Set.of(captionRef), (batch, labels) -> seen.addAll(batch.items()), errors::add);
        read.accept(1);
        ui.remove().run(); // Old caption completion is queued.
        read.accept(2);
        while (!ui.isEmpty()) ui.remove().run();
        assertEquals(List.of(2), seen);
        read.accept(3);
        pages.clear();
        while (!ui.isEmpty()) ui.remove().run();
        read.accept(4);
        session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
        while (!ui.isEmpty()) ui.remove().run();
        assertEquals(List.of(2), seen);
        assertTrue(errors.isEmpty());
    }
}
