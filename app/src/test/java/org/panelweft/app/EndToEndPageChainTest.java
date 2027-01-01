package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.page.*;
import org.panelweft.generation.plan.PlanWorkflow;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.generation.page.PageLayoutModel.stacked;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** B-S3-10. Publish the chosen simulation and an offline hand correction in the same real project. */
class EndToEndPageChainTest {
    private static final int INK = 0xb42945;
    private static final PageRenderProfile PROFILE = new PageRenderProfile(144, 232, 8, 8, 16, "#ffffff", 12, 150);
    @TempDir Path home;
    private final GenerationRepository repository = new GenerationRepository();
    private final PlanPageWorkbenchProbe.Module module = new PlanPageWorkbenchProbe.Module();
    private ProjectRuntime runtime;
    private Session session;
    private DemoProject demo;
    private UpdateStory story;
    private CandidateAdoption adoption;
    private LocalGeneration local;
    private PlanWorkflow plans;

    private Path project() { return home.resolve("两条成页路径"); }
    private Query query() { return new Query(session, randomUUID()); }
    private static OperationId id() { return new OperationId(randomUUID()); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }
    private Order order() { return ok(runtime.structures().order(query(), OrderKind.PAGES)); }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(25, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = await(stage);
        assertEquals(Status.OK, result.status(), () -> result.problem().code() + " " + result.problem().message());
        return result.value();
    }

    private int count(String table) {
        return SqliteProjectStorage.inspect(project(), () -> sql().query("SELECT count(*) FROM " + table,
                row -> row.getInt(1)).getFirst());
    }

    @BeforeEach void seed() {
        runtime = ProjectRuntime.assemble(home.resolve("目录"), module);
        demo = DemoProject.seedForUpdate(runtime, project());
        session = demo.session();
        story = new UpdateStory(runtime, null, demo);
        story.create();
        plans = new PlanWorkflow(session, runtime.plans(), runtime.queries(), runtime.commands(),
                runtime, repository, module.tx);
        local = ok(runtime.localGeneration().orElseThrow().execute(session,
                service -> CompletableFuture.completedFuture(new Result<>(Status.OK, service, null))));
        local.planGuard(plans::beforeSend);
        adoption = adoption();
    }

    private CandidateAdoption adoption() {
        return new CandidateAdoption(session, repository, module.tx, runtime.queries(), runtime.commands(),
                runtime.resources(), runtime.candidates(), runtime);
    }

    @AfterEach void close() { runtime.close(); }

    @ParameterizedTest @ValueSource(ints = {2, 3})
    void onlySecondCandidateThenHandEditPublishDistinctPngsWithoutChangingOtherSlots(int runs) throws Exception {
        var order = order();
        assertEquals(demo.page().asset(), order.members().getFirst());
        var tail = ok(runtime.queries().summary(query(), order.members().getLast())).current();
        var original = detail(demo.frame()).content();
        var draw = new Location(View.GENERATE, session, story.shot.asset(), story.shot, null, null,
                null, null, null, null, story.plan, story.draw.id());
        var page = new Location(View.PAGE, session, demo.page().asset(), demo.page(), null, null,
                null, null, null, null, story.plan, story.replace.id());
        var candidates = runSimulations(draw, runs);
        var selected = candidates.get(1);
        assertEquals(story.shot, selected.source().shot());
        assertEquals(demo.frame(), selected.source().originalFrame());
        assertEquals(LocalGeneration.MOCK.endpoint(), selected.source().endpoint());
        assertTrue(selected.source().prompt().contains("构图 2"));
        assertEquals(StepState.AWAITING_ACCEPTANCE, story.read().ordered().getFirst().state());
        assertEquals(StepState.WAITING, story.read().ordered().getLast().state());
        assertEquals(Status.FAILED, await(plans.startPage(page)).status());
        assertEquals(0, count("generation_archive"));
        assertEquals(demo.frame(), detail(demo.frame()).info().current());
        for (var other : candidates) {
            if (!other.equals(selected)) ok(adoption.reject(ok(adoption.review(other.source().candidate()))));
        }
        var review = ok(adoption.review(selected.source().candidate()));
        var delivered = await(adoption.adopt(review, "甲 · 远眺", "采用第二次模拟"));
        assertEquals(Status.OK, delivered.outcome().status());
        var receipt = delivered.outcome().value();
        var generated = receipt.versions().getFirst().saved();
        assertEquals(receipt, await(adoption.reconcile(review)).outcome().value());
        assertTrue(await(adoption.acknowledge(delivered)));
        assertEquals(Status.FAILED, await(adoption.adopt(review, "甲 · 远眺", "采用第二次模拟")).outcome().status());
        assertEquals(generated, ok(plans.saved(draw, receipt)).step().result());
        assertEquals(2, detail(generated).info().versionNumber());
        assertEquals(story.role, detail(generated).effective().getLast().input());
        assertEquals(demo.page(), detail(demo.page()).info().current());

        var simulatedPage = swap(demo.page(), demo.frame(), generated, page);
        assertTrue(story.read().ordered().stream().allMatch(step -> step.state() == StepState.DONE));
        var simulated = publish(simulatedPage, generated, "模拟");
        // The 8×8 mock checkerboard occupies the centred 96×96 top image.
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int blue = simulated.getRGB(30 + 12 * x, 14 + 12 * y) & 0xff;
                assertTrue((x + y) % 2 == 0 ? blue < 175 : blue > 230);
            }
        }
        assertNotEquals(0xffffff, simulated.getRGB(72, 160) & 0xffffff);

        var manual = handEdit(generated);
        assertEquals(3, detail(manual).info().versionNumber());
        assertEquals(Origin.IMPORTED, detail(manual).info().origin());
        assertNull(detail(manual).generation());
        assertEquals(detail(generated).effective(), detail(manual).effective());
        assertEquals(simulatedPage, detail(demo.page()).info().current());
        var editedPage = swap(simulatedPage, generated, manual, null);
        assertEquals(runs, local.calls());

        ok(runtime.close(session));
        session = ok(runtime.open(null, null, project())).session();
        assertNotEquals(demo.session(), session);
        assertEquals(order, order());
        assertEquals(tail, detail(tail).info().current());
        assertEquals(original, detail(demo.frame()).content());
        assertEquals(selected.source(), detail(generated).generation());
        assertEquals(stacked(demo.frame(), story.keep), detail(demo.page()).content());
        assertEquals(stacked(generated, story.keep), detail(simulatedPage).content());
        assertEquals(stacked(manual, story.keep), detail(editedPage).content());
        var corrected = publish(editedPage, manual, "手修");
        assertEquals(INK, corrected.getRGB(72, 56) & 0xffffff);
        assertArrayEquals(simulated.getRGB(8, 112, 128, 96, null, 0, 128),
                corrected.getRGB(8, 112, 128, 96, null, 0, 128));
        var reopened = adoption();
        for (var candidate : candidates) {
            var current = ok(reopened.review(candidate.source().candidate()));
            assertEquals(candidate.equals(selected) ? CandidateRecord.State.ADOPTED : CandidateRecord.State.REJECTED,
                    current.row().state());
            assertEquals(Access.AVAILABLE, ok(runtime.resources().inspect(query(), current.view().image())).access());
        }
        assertEquals(runs, count("gen_task"));
        assertEquals(runs, count("gen_call WHERE mode='MOCK'"));
        assertEquals(0, count("gen_call WHERE mode='REAL'"));
        assertEquals(1, count("generation_archive"));
        assertEquals(1, count("gen_candidate WHERE state='ADOPTED'"));
        assertEquals(0, count("resource_hold WHERE purpose IN ('READ','EXPORT')"));
    }

    private List<CandidateView> runSimulations(Location draw, int runs) {
        var plain = new Location(View.GENERATE, session, story.shot.asset(), story.shot, null, null,
                null, null, null, null, null, null);
        var links = ok(plans.read(draw)).selectedLinks();
        var views = new ArrayList<CandidateView>();
        for (int number = 1; number <= runs; number++) {
            var draft = new GenerationDraft(new TaskId(randomUUID()), links, demo.frame(), "构图 " + number,
                    new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
            var confirmation = id();
            if (number == 2) {
                var preview = ok(plans.preview(local, draw, draft));
                views.add(ok(plans.generate(local, preview, confirmation)));
                assertEquals(Status.FAILED, await(plans.generate(local, preview, confirmation)).status());
            } else {
                var preview = ok(local.preview(plain, draft));
                var view = ok(local.generate(preview, confirmation));
                assertEquals(view, ok(local.generate(preview, confirmation)));
                views.add(view);
            }
            assertEquals(number, local.calls());
            assertEquals(number, count("gen_candidate"));
        }
        return views;
    }

    private Ref handEdit(Ref frame) throws IOException {
        var file = home.resolve("手修原件.png");
        var image = new BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 96; y++) {
            for (int x = 0; x < 96; x++) image.setRGB(x, y, INK);
        }
        assertTrue(ImageIO.write(image, "png", file.toFile()));
        var ready = ok(runtime.resources().prepare(session, file));
        var prior = detail(frame);
        var edit = new AssetEdit(Kind.FRAME, frame, prior.linkRevision(), prior.name(),
                new ImageContent(ready.image().id()), prior.effective(), ready.preparation(), null, "手修菱形袖章");
        var write = new Write(session, id(), null, new DraftMark(new DraftId(randomUUID()), 1), null);
        var receipt = ok(runtime.commands().save(write, edit));
        assertEquals(receipt, ok(runtime.commands().save(write, edit)));
        return receipt.versions().getFirst().saved();
    }

    private Ref swap(Ref page, Ref old, Ref replacement, Location planned) {
        var service = new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands());
        var hints = ok(service.loadHints(session, page));
        var drafts = new PageDraftCoordinator(runtime.drafts(), new DraftId(randomUUID()));
        var change = List.of(new SlotChange(Position.TOP, old, replacement));
        var started = planned == null ? null : ok(plans.startPage(planned));
        if (started != null) assertEquals(change, started.changes());
        var frozen = ok(service.preview(session, drafts, hints, change, List.of(), null, "仅替换上格"));
        assertEquals(page, detail(page).info().current());
        UUID step = started == null ? null : ok(plans.pageReady(started)).step().spec().id();
        var operation = id();
        var receipt = ok(service.commit(session, drafts, frozen, operation, step));
        assertEquals(receipt, ok(service.reconcile(session, drafts, frozen, operation)));
        var saved = receipt.versions().getFirst().saved();
        if (started != null) assertEquals(saved, ok(plans.saved(planned, receipt)).step().result());
        assertEquals(stacked(replacement, story.keep), detail(saved).content());
        return saved;
    }

    private BufferedImage publish(Ref page, Ref frame, String name) throws IOException {
        var range = new PageRange(1, 1);
        var checks = new ExportPreflightService(runtime.queries(), runtime.resources());
        var exporter = new ExportService(runtime.platform(), runtime.resources());
        var preview = ok(checks.preview(session, range));
        // Old shot references are still intentional. A new frame does not waive the review.
        assertTrue(preview.sampleRequired());
        assertEquals(Code.STATE_CONFLICT, await(checks.confirm(session, range, preview, false)).problem().code());
        for (var output : List.of(frame, page)) {
            var impacts = ok(runtime.dependencies().impacts(new Window(query(), 0, 50, null), output));
            for (var issue : impacts.items().stream().flatMap(item -> item.causes().stream()).toList()) {
                if (issue.state() != IssueState.OPEN) continue;
                assertEquals(output, issue.output());
                assertEquals(demo.role(), issue.actual());
                assertEquals(story.role, issue.target());
                var keep = new Decision(issue.id(), issue.revision(), output, issue.actual(), issue.target(),
                        Choice.KEEP, "上格使用菱形袖章，沿用分镜构图。下格发生于换装前。");
                ok(runtime.dependencies().review(new Write(session, id(), null, null, null), keep));
            }
        }
        preview = ok(checks.preview(session, range));
        assertFalse(preview.sampleRequired());
        var confirmed = ok(checks.confirm(session, range, preview, false));
        var frozen = confirmed.snapshot().pages().getFirst();
        assertEquals(1, frozen.number());
        assertEquals(page, frozen.page());
        assertEquals(List.of(((ImageContent) detail(frame).content()).resource(),
                ((ImageContent) detail(story.keep).content()).resource()), frozen.originals());
        assertEquals(stacked(frame, story.keep), frozen.layout());
        var target = ok(runtime.platform().exportDirectory(session)).resolve(name + "-0001.png");
        var plan = ok(exporter.inspect(session, confirmed, PROFILE, List.of(target)));
        var batch = await(exporter.publish(session, plan, Set.of()));
        assertTrue(batch.allPublished(), batch::toString);
        assertEquals(target, batch.published().getFirst().path());
        assertFalse(Files.exists(plan.targets().getFirst().seen().temporary()));
        var image = ImageIO.read(target.toFile());
        assertNotNull(image);
        assertEquals(144, image.getWidth());
        assertEquals(232, image.getHeight());
        return image;
    }
}
