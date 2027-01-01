package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.generation.task.PromptSegment;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the non-FX side of ordinary redraw, including the actual Core archive after reopening. */
class RedrawInputSnapshotTest {
    @TempDir Path home;
    private final StudioSandbox module = new StudioSandbox();
    private final TaskId task = new TaskId(randomUUID());
    private ProjectRuntime runtime;
    private Location entry;
    private Ref frame;
    private Link source;
    private List<Link> selected;
    private Path project() { return home.resolve("镜中人物"); }

    @BeforeEach void seed() {
        runtime = ProjectRuntime.assemble(home.resolve("目录"), module);
        var demo = DemoProject.seedForUpdate(runtime, project());
        var story = new UpdateStory(runtime, null, demo);
        frame = demo.frame();
        entry = new Location(View.GENERATE, demo.session(), story.shot.asset(), story.shot, null, null,
                null, null, null, null, null, null);
        var shot = ok(runtime.queries().detail(new Query(demo.session(), randomUUID()), story.shot));
        var scene = shot.effective().stream().filter(l -> l.use() == Use.SCENE).findFirst().orElseThrow().input();
        source = new Link(story.shot, Use.SOURCE, "分镜位置", "原镜头", null, null);
        selected = List.of(new Link(story.role, Use.CHARACTER, "主角", "正面", null, null),
                new Link(story.role, Use.CHARACTER, "镜中人物", "倒影", null, null),
                new Link(scene, Use.SCENE, "远景", "实景", null, null),
                new Link(scene, Use.SCENE, "shot", "玻璃反射", null, null));
    }

    @AfterEach void close() { runtime.close(); }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(12, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().message());
        return result.value();
    }

    private GenerationDraft draft(Link shot, List<Link> links) {
        return new GenerationDraft(task, links, frame, "玻璃窗前", new Parameters(1, 1024, 1024, null),
                LocalGeneration.MOCK.endpoint().id(), null, shot);
    }

    @Test void repeatedRoleAndScenePositionsReachTheConfirmedTaskAndOneFormalArchive() {
        var local = module.local;
        var session = entry.session();
        var links = new ArrayList<Link>();
        links.add(source);
        links.addAll(selected);
        var preview = ok(local.preview(entry, draft(source, selected)));
        assertEquals(source, preview.source());
        assertEquals(selected, preview.selectedLinks());
        assertEquals(links.stream().map(Link::position).toList(),
                preview.promptSegments().stream().map(PromptSegment::position).toList());
        assertEquals(links.stream().map(Link::input).toList(),
                preview.promptSegments().stream().map(PromptSegment::source).toList());
        assertFalse(preview.prompt().contains("玻璃反射"), "link notes must stay local");
        var operation = new OperationId(randomUUID());
        var view = ok(local.generate(preview, operation));
        assertEquals(preview.prompt(), view.source().prompt());
        assertEquals(links, view.source().inputs());
        var stored = await(module.transactions.read(session, () -> module.repository.findInputs(session, task)));
        assertEquals(links, stored.stream().map(row -> new Link(row.input(), row.useKind(), row.position(),
                row.note(), null, null)).toList());
        var otherNote = new Link(source.input(), Use.SOURCE, source.position(), "已修改", null, null);
        var changed = ok(local.preview(entry, draft(otherNote, selected)));
        assertEquals(Code.OPERATION_MISMATCH, await(local.generate(changed, operation)).problem().code());
        assertEquals(1, local.calls());
        assertEquals(0, module.requests.get());

        var adoption = new CandidateAdoption(session, module.repository, module.transactions, runtime.queries(),
                runtime.commands(), runtime.resources(), runtime.candidates(), runtime);
        var review = ok(adoption.review(view.source().candidate()));
        var result = await(adoption.adopt(review, "甲 · 远眺", "保留取材位置"));
        assertEquals(Status.OK, result.outcome().status());
        var saved = result.outcome().value().versions().getFirst().saved();
        assertTrue(await(adoption.acknowledge(result)));
        ok(runtime.close(session));
        var current = ok(runtime.open(null, null, project())).session();
        assertNotEquals(session, current);
        var formal = ok(runtime.queries().detail(new Query(current, randomUUID()), saved));
        assertEquals(frame.asset(), saved.asset());
        assertEquals(2, formal.info().versionNumber());
        assertEquals(view.source(), formal.generation());
        assertEquals(links, formal.original());
        assertEquals(links, formal.effective());
    }

    @Test void rejectsDuplicatePositionsWrongShotAndUnsupportedSourceWithoutDispatch() {
        var collision = new Link(source.input(), Use.SOURCE, selected.getFirst().position(), null, null, null);
        assertTrue(await(module.local.preview(entry, draft(collision, selected))).problem().message().contains("位置互不重复"));
        var wrongShot = new Link(frame, Use.SOURCE, source.position(), null, null, null);
        var chapter = new Link(source.input(), Use.SOURCE, source.position(), null, frame, 0);
        var repeated = selected.getFirst();
        var changedNote = new Link(repeated.input(), repeated.use(), repeated.position(), "备注不同", null, null);
        for (var bad : List.of(draft(collision, selected), draft(wrongShot, selected), draft(chapter, selected),
                draft(source, List.of(repeated, changedNote)), draft(source, List.of(source)))) {
            var reply = await(module.local.preview(entry, bad));
            assertEquals(Code.INVALID_ARGUMENT, reply.problem().code());
        }
        assertEquals(0, module.local.calls());
        assertEquals(0, module.requests.get());
    }
}
