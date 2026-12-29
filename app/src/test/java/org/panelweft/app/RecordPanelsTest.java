package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.core.OverviewQuery.Change;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class RecordPanelsTest {
    @TempDir Path home;

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static List<Change> changes(ProjectRuntime runtime) {
        return ok(runtime.overview().changes(new Query(runtime.session().orElseThrow(), randomUUID())));
    }

    private static ChangesPanel.Group pending(ProjectRuntime runtime) {
        return ChangesPanel.Group.of(changes(runtime).stream().filter(Change::pending).toList());
    }

    @Test void reviewRefreshesOnlyOneReasonAndKeepsTheExactVersionInHistory() {
        try (var runtime = new ProjectRuntime(home.resolve("index"), List.of())) {
            var demo = DemoProject.seed(runtime, home.resolve("demo"));
            var session = demo.session();
            var query = new Query(session, randomUUID());
            // A new shot version adds another independent cause to the existing frame.
            var shot = ok(runtime.queries().detail(query, demo.frame())).effective().getFirst().input();
            var base = ok(runtime.queries().detail(query, shot));
            var edit = new AssetEdit(Kind.SHOT, shot, base.linkRevision(), base.name(),
                    new TextContent("远眺修订版", "", ""), base.effective(), null, null, null);
            var write = new Write(session, new OperationId(randomUUID()), null,
                    new DraftMark(new DraftId(randomUUID()), 1), null);
            var saved = ok(runtime.commands().save(write, edit));
            ok(runtime.acknowledge(Optional.of(session), saved.key(), Status.OK));
            var before = pending(runtime);
            var caption = before.outputs().keySet().stream().filter(c -> c.ref().equals(demo.frame()))
                    .findFirst().orElseThrow();
            var rows = before.outputs().get(caption);
            assertEquals(2, rows.size());
            var causes = ok(runtime.dependencies().impacts(new Window(query, 0, 40, null), demo.frame()))
                    .items().getFirst().causes();
            var chosen = causes.stream().filter(i -> i.actual().equals(demo.role())).findFirst().orElseThrow();
            var keep = new Decision(chosen.id(), chosen.revision(), chosen.output(), chosen.actual(), chosen.target(),
                    Choice.KEEP, "角色背对镜头");
            var receipt = ok(runtime.dependencies().review(
                    new Write(session, new OperationId(randomUUID()), null, null, null), keep));
            ok(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));

            var after = pending(runtime);
            assertEquals(before.assets(), after.assets());
            assertEquals(before.causes() - 1, after.causes());
            assertEquals(rows.stream().filter(c -> !c.issue().equals(chosen.id())).toList(), after.outputs().get(caption));
            assertTrue(changes(runtime).stream().anyMatch(c -> c.reviewed() && !c.pending()
                    && c.issue().equals(chosen.id()) && c.output().ref().equals(demo.frame())));
            var current = ok(runtime.dependencies().impacts(new Window(query, 0, 100, null), null));
            assertEquals(current.items().stream().mapToInt(i -> i.causes().size()).sum(), after.causes());
            assertTrue(ok(runtime.pending(runtime.session())).isEmpty());

            ok(runtime.close(session));
            ok(runtime.open(null, session.project(), home.resolve("demo")));
            assertEquals(after, pending(runtime));
            assertTrue(changes(runtime).stream().anyMatch(c -> c.issue().equals(chosen.id()) && c.reviewed()));
            assertEquals(Code.SESSION_INVALID, runtime.overview().changes(query).toCompletableFuture().join().problem().code());
        }
    }

    @Test void formalAndCompletedPlanLinksRestoreTheSamePlanWithoutStartingAnySteps() throws Exception {
        var participant = new CandidateFixture();
        try (var runtime = new ProjectRuntime(home.resolve("index"), CandidateFixture.migrations(), participant)) {
            var demo = DemoProject.seedForUpdate(runtime, home.resolve("demo"));
            var story = new UpdateStory(runtime, participant, demo);
            var id = story.create();
            var initial = story.read();
            assertFalse(PlansPanel.completed(initial));
            var destination = PlansPanel.destination(demo.session(), initial);
            assertEquals(View.PLAN, destination.view());
            assertEquals(id, destination.plan());
            assertNull(destination.step());
            assertNull(RouteChecks.check(runtime, destination).toCompletableFuture().join());
            assertEquals(initial, story.read());

            story.report(story.draw, Fact.STARTED);
            var candidate = story.candidate();
            story.report(story.draw, Fact.READY_TO_ACCEPT);
            var image = story.adopt(candidate).versions().getFirst().saved();
            assertFalse(PlansPanel.completed(story.read()));
            story.report(story.replace, Fact.STARTED);
            story.swap(image);
            var completed = story.read();
            assertTrue(PlansPanel.completed(completed));
            assertEquals(destination, PlansPanel.destination(demo.session(), completed));
            assertNull(RouteChecks.check(runtime, destination).toCompletableFuture().join());
            assertEquals(completed, story.read());
            assertTrue(ok(runtime.pending(runtime.session())).isEmpty());
        }
    }
}
