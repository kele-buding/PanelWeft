package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.core.OverviewQuery;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class OverviewQueryTest {
    @TempDir Path home;

    private static <T> T value(CompletionStage<Result<T>> stage) {
        var reply = stage.toCompletableFuture().orTimeout(30, TimeUnit.SECONDS).join();
        assertEquals(Status.OK, reply.status(), () -> reply.problem().code().name());
        return reply.value();
    }

    private static OverviewQuery.Snapshot overview(ProjectRuntime runtime) {
        var query = new Query(runtime.session().orElseThrow(), randomUUID());
        return value(runtime.overview().load(query));
    }

    @Test void allAssetsCountEvenBeyondAPageButDraftsNeverMasqueradeAsSaves() {
        try (var runtime = new ProjectRuntime(home.resolve("索引"), List.of())) {
            var created = value(runtime.create(new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                    home.resolve("空白项目"), "空白项目", "未添加内容")));
            var session = value(runtime.open(null, created.id(), created.directory())).session();
            assertTrue(overview(runtime).counts().isEmpty());
            for (int i = 0; i < 45; i++) {
                var edit = new AssetEdit(Kind.CHARACTER, null, null, "角色" + i,
                        new TextContent("新设定", "", ""), List.of(), null, null, null);
                var mark = new DraftMark(new DraftId(randomUUID()), 0);
                value(runtime.drafts().put(session, mark, edit));
                if (i == 44) break;
                var saved = value(runtime.commands().save(new Write(session,
                        new OperationId(randomUUID()), null, mark, null), edit));
                value(runtime.acknowledge(Optional.of(session), saved.key(), Status.OK));
            }
            var page = overview(runtime);
            assertEquals(Map.of(Kind.CHARACTER, 44L), page.counts());
            assertEquals(5, page.recent().size());
            assertTrue(page.recent().stream().noneMatch(s -> s.caption().name().equals("角色44")));
            assertTrue(page.frames().isEmpty() && page.pages().isEmpty() && page.issues().isEmpty());
            value(runtime.close(session));
            value(runtime.open(null, created.id(), created.directory()));
            assertEquals(Code.SESSION_INVALID, runtime.overview().load(new Query(session, randomUUID()))
                    .toCompletableFuture().join().problem().code());
            assertEquals(page, overview(runtime));
        }
    }

    @Test void issueTotalsMatchAllImpactPagesAndKeepOnlyLivePendingCauses() {
        try (var runtime = new ProjectRuntime(home.resolve("索引"), List.of())) {
            var demo = DemoProject.seedForUpdate(runtime, home.resolve("潮汐邮局"));
            var snapshot = overview(runtime);
            assertEquals(Kind.values().length, snapshot.counts().size());
            assertEquals(2L, snapshot.counts().get(Kind.PROP)); // includes the disabled letter
            assertEquals(3, snapshot.frames().size());
            assertEquals(2, snapshot.pages().size());
            assertTrue(snapshot.pages().stream().anyMatch(s -> s.caption().ref().equals(demo.page())));
            var all = new ArrayList<Issue>();
            var window = new Window(new Query(demo.session(), randomUUID()), 0, 1, null);
            while (true) {
                var batch = value(runtime.dependencies().impacts(window, null));
                batch.items().forEach(impact -> all.addAll(impact.causes()));
                if (batch.nextOffset() == null) break;
                window = new Window(batch.query(), batch.nextOffset(), 1, batch.revision());
            }
            assertTrue(all.size() > 1);
            assertTrue(snapshot.issues().containsKey(IssueKind.DISABLED));
            for (var kind : IssueKind.values()) {
                var causes = all.stream().filter(issue -> issue.kind() == kind).toList();
                var actual = snapshot.issues().getOrDefault(kind, new OverviewQuery.Issues(0, 0));
                assertEquals(causes.size(), actual.problems());
                assertEquals(causes.stream().map(i -> i.output().asset()).distinct().count(), actual.assets());
            }
            assertTrue(value(runtime.pending(runtime.session())).isEmpty());
        }
    }

    @Test void switchingCurrentPointerAndViewingAnAssetNeverForgeASave() {
        try (var runtime = new ProjectRuntime(home.resolve("索引"), List.of())) {
            var demo = DemoProject.seed(runtime, home.resolve("潮汐邮局"));
            var query = new Query(demo.session(), randomUUID());
            var role = value(runtime.queries().summary(query, demo.role().asset()));
            var before = overview(runtime);
            value(runtime.queries().detail(query, demo.frame()));
            assertEquals(before, overview(runtime));
            var write = new Write(demo.session(), new OperationId(randomUUID()), null, null, null);
            var receipt = value(runtime.versions().switchTo(write, role.current(), demo.role()));
            var after = overview(runtime);
            assertEquals(before.recent().stream().map(OverviewQuery.Saved::at).toList(),
                    after.recent().stream().map(OverviewQuery.Saved::at).toList());
            var latest = after.recent().stream().map(OverviewQuery.Saved::caption)
                    .filter(row -> row.ref().equals(role.current())).findFirst().orElseThrow();
            assertEquals(2, latest.number());
            assertFalse(latest.current());
            assertEquals(receipt.key(), value(runtime.pending(runtime.session())).getFirst().key());
        }
    }

    @Test void resumeFollowsOnlyUnfinishedStepsAndDisappearsAfterTheLastSave() throws Exception {
        var participant = new CandidateFixture();
        try (var runtime = new ProjectRuntime(home.resolve("索引"), CandidateFixture.migrations(), participant)) {
            var demo = DemoProject.seedForUpdate(runtime, home.resolve("潮汐邮局"));
            var story = new UpdateStory(runtime, participant, demo);
            var id = story.create();
            var initial = overview(runtime);
            assertEquals(1, initial.unfinished());
            var next = initial.plans().getFirst();
            assertEquals(id, next.plan());
            assertEquals(story.draw.id(), next.step());
            assertEquals(2, next.remaining());
            story.report(story.draw, Fact.STARTED);
            var candidate = story.candidate();
            story.report(story.draw, Fact.READY_TO_ACCEPT);
            var saved = story.adopt(candidate).versions().getFirst().saved();
            var after = overview(runtime).plans().getFirst();
            assertEquals(story.replace.id(), after.step());
            assertEquals(1, after.remaining());
            story.report(story.replace, Fact.STARTED);
            story.swap(saved);
            var done = overview(runtime);
            assertEquals(0, done.unfinished());
            assertTrue(done.plans().isEmpty());
        }
    }
}
