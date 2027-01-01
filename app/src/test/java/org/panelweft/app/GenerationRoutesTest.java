package org.panelweft.app;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/** Formal workbench route checks against the same project and local provider as Desktop. */
class GenerationRoutesTest {
    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().message());
        return result.value();
    }

    private static Location at(View view, Session scope, AssetId asset, DraftId draft) {
        return new Location(view, scope, asset, null, null, draft, null, null, null, null, null, null);
    }

    @Test void editorLinksPreserveExactVersionsAndSeparatePageModes(@TempDir Path root) {
        try (var runtime = ProjectRuntime.production(root.resolve("home"))) {
            var demo = SampleProject.seed(runtime, root.resolve("project"), false);
            var scope = demo.session();
            var page = demo.page();
            var live = at(View.PAGE, scope, page.asset(), null);
            var pinned = EvidenceViews.at(View.PAGE, scope, page);
            var frame = EvidenceViews.at(View.FRAME, scope, demo.frame());
            var plan = new Location(View.PAGE, scope, page.asset(), page, null, null,
                    null, null, null, null, randomUUID(), randomUUID());
            assertEquals(live, ok(EditorRoutes.resolve(runtime, at(View.EDIT, scope, page.asset(), null),
                    ignored -> true)).location());
            assertEquals(pinned, ok(EditorRoutes.resolve(runtime, EvidenceViews.at(View.EDIT, scope, page),
                    ignored -> true)).location());
            assertEquals(frame, ok(EditorRoutes.resolve(runtime, at(View.EDIT, scope, demo.frame().asset(), null),
                    ignored -> true)).location());
            assertNull(await(RouteChecks.check(runtime, frame)));
            assertNull(await(RouteChecks.check(runtime, pinned)));
            assertEquals(Code.INVALID_ARGUMENT, await(RouteChecks.check(runtime, at(View.FRAME, scope, demo.frame().asset(), null))));
            assertEquals(Code.ILLEGAL_REFERENCE, await(RouteChecks.check(runtime, at(View.PAGE, scope, demo.frame().asset(), null))));
            var detail = ok(runtime.queries().detail(new Query(scope, randomUUID()), page));
            var mark = new DraftMark(new DraftId(randomUUID()), 1);
            var edit = new PageEdit(page, "保存前的画页", (PageLayout) detail.content(), null, null,
                    detail.linkRevision(), null, null);
            ok(runtime.drafts().put(scope, mark, edit));
            var draft = at(View.PAGE, scope, page.asset(), mark.draft());
            assertNull(await(RouteChecks.check(runtime, draft)));
            assertEquals(Code.STATE_CONFLICT, await(RouteChecks.check(runtime, at(View.EDIT, scope, page.asset(), mark.draft()))));
            var stale = new Location(View.PAGE, scope, page.asset(), page, null, mark.draft(),
                    null, null, null, null, null, null);
            assertTrue(ViewRegistry.sameTab(stale, draft));
            assertFalse(ViewRegistry.sameTab(stale, pinned));
            assertFalse(ViewRegistry.sameTab(stale, live));
            assertFalse(ViewRegistry.sameTab(live, pinned));
            for (var ordinary : List.of(pinned, draft, live, stale)) assertFalse(ViewRegistry.sameTab(plan, ordinary));
        }
    }

    private static GenerationSource generate(ProjectRuntime runtime, Location shot, String prompt) {
        var module = runtime.localGeneration().orElseThrow();
        var draft = new GenerationDraft(new TaskId(randomUUID()), List.of(), null, prompt,
                new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
        var preview = ok(module.execute(shot.session(), local -> local.preview(shot, draft)));
        return ok(module.execute(shot.session(), local -> local.generate(preview, new OperationId(randomUUID())))).source();
    }

    private static Location task(Session session, TaskId task, CandidateId candidate) {
        return new Location(candidate == null ? View.TASK : View.CANDIDATE, session, null, null, null,
                null, null, null, task, candidate, null, null);
    }

    @Test void onlyTheOriginalTaskAndSessionMayOpenItsCandidateAndRoutesNeverAcknowledge(@TempDir Path root) {
        try (var runtime = ProjectRuntime.production(root.resolve("home"))) {
            var project = root.resolve("project");
            var demo = SampleProject.seed(runtime, project, false);
            var scope = demo.session();
            var source = ok(runtime.queries().detail(new Query(scope, randomUUID()), demo.frame()))
                    .effective().stream().filter(link -> link.use() == Use.SOURCE).findFirst().orElseThrow();
            var shot = EvidenceViews.at(View.GENERATE, scope, source.input());
            var first = generate(runtime, shot, "薄雾");
            var second = generate(runtime, shot, "霞光");
            var task = task(scope, first.task(), null);
            var review = task(scope, first.task(), first.candidate());
            var before = ok(runtime.pending(runtime.session()));
            assertFalse(before.isEmpty());
            assertNull(await(RouteChecks.check(runtime, task)));
            assertNull(await(RouteChecks.check(runtime, review)));
            assertTrue(ViewRegistry.sameTab(task, task(scope, first.task(), null)));
            assertTrue(ViewRegistry.sameTab(review, task(scope, first.task(), first.candidate())));
            assertFalse(ViewRegistry.sameTab(review, task));
            assertFalse(ViewRegistry.sameTab(review, task(scope, second.task(), second.candidate())));
            assertEquals(Code.STATE_CONFLICT, await(RouteChecks.check(runtime, task(scope, second.task(), first.candidate()))));
            assertNotNull(await(RouteChecks.check(runtime, task(scope, first.task(), new CandidateId(randomUUID())))));
            assertNotNull(await(RouteChecks.check(runtime, task(scope, new TaskId(randomUUID()), first.candidate()))));
            assertEquals(before, ok(runtime.pending(runtime.session())));
            ok(runtime.close(scope));
            var reopened = ok(runtime.open(null, scope.project(), project)).session();
            assertEquals(Code.SESSION_INVALID, await(RouteChecks.check(runtime, review)));
            assertNull(await(RouteChecks.check(runtime, task(reopened, first.task(), first.candidate()))));
        }
    }
}
