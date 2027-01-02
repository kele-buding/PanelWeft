package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.page.*;
import org.panelweft.generation.provider.BailianModels;
import org.panelweft.generation.task.*;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Production runtime, real settings file and native-store boundary, controlled catalog, POST and download. */
class RealGenerationIntegrationTest {
    @TempDir Path root;
    private final ControlledImages wire = new ControlledImages();
    private ProjectRuntime runtime;
    private LocalGeneration local;
    private Session session;
    private Ref shot, role, scene, prop;
    private ServiceSetting setting;

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(30, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> response) {
        var reply = await(response);
        assertEquals(Status.OK, reply.status(), () -> reply.problem().code() + " " + reply.problem().message());
        return reply.value();
    }

    private static OperationId id() { return new OperationId(randomUUID()); }
    private Query query() { return new Query(session, randomUUID()); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }
    private Path project() { return root.resolve("项目"); }
    private ProjectRuntime start() { return ProjectRuntime.production(root.resolve("平台"), wire.services()); }
    private int count(String table) {
        return SqliteProjectStorage.inspect(project(), () -> sql().query("SELECT count(*) FROM " + table,
                row -> row.getInt(1)).getFirst());
    }

    private static LocalGeneration local(ProjectRuntime runtime) {
        return ok(runtime.localGeneration().orElseThrow().execute(runtime.session().orElseThrow(),
                service -> CompletableFuture.completedFuture(org.panelweft.core.Results.ok(service))));
    }

    @BeforeEach void setup() {
        runtime = start();
        assertEquals(List.of(LocalGeneration.MOCK), ok(runtime.platform().settings()));
        var demo = DemoProject.seed(runtime, project());
        session = demo.session();
        local = local(runtime);
        shot = detail(demo.frame()).effective().getFirst().input();
        role = EvidenceProbe.text(runtime, session, Kind.CHARACTER, null, "巡夜人", "绿色雨衣");
        scene = EvidenceProbe.text(runtime, session, Kind.SCENE, null, "候车厅", "窗外落雪");
        prop = EvidenceProbe.text(runtime, session, Kind.PROP, null, "手灯", "纸罩蓝灯");
        var endpoint = new Endpoint(randomUUID(), Mode.REAL, ControlledImages.ROOT, BailianModels.DEFAULT_MODEL);
        setting = ok(runtime.platform().configure(new ServiceSetting(endpoint, true, 0)));
        assertEquals(1, setting.revision());
        assertEquals(Status.FAILED, await(local.connections().probe(setting)).status());
        assertEquals(0, wire.probes.get());
        var secret = wire.sampleSecret().toCharArray();
        ok(runtime.credentials().set(endpoint, secret));
        assertArrayEquals(new char[secret.length], secret);
        setting = real();
        assertEquals(2, setting.revision());
        assertTrue(ok(local.connections().probe(setting)).catalogVerified());
        assertFalse(local.verified(setting));
        assertEquals(0, wire.posts.get());
    }

    private ServiceSetting real() {
        return ok(runtime.platform().settings()).stream().filter(s -> s.endpoint().mode() == Mode.REAL)
                .findFirst().orElseThrow();
    }

    @AfterEach void stop() { runtime.close(); }

    private void restart() {
        ok(runtime.close(session));
        runtime.close();
        runtime = start();
        session = ok(runtime.open(null, null, project())).session();
        local = local(runtime);
        assertTrue(local.connections().cached(real()).isEmpty());
    }

    private Location entry(View view, Ref ref, UUID plan, UUID step) {
        return new Location(view, session, ref.asset(), ref, null, null, null, null, null, null, plan, step);
    }

    private GenerationDraft draft(Ref frame, List<Link> inputs) {
        return new GenerationDraft(new TaskId(randomUUID()), inputs, frame, "暮色，逆光",
                new Parameters(1, 1024, 1024, null), setting.endpoint().id());
    }

    private GenerationPreview preview() {
        var inputs = List.of(new Link(prop, Use.PROP, "手持", null, null, null),
                new Link(scene, Use.SCENE, "背景", null, null, null),
                new Link(role, Use.CHARACTER, "主角", null, null, null));
        return ok(local.preview(entry(View.GENERATE, shot, null, null), draft(null, inputs)));
    }

    private Receipt commit(CompletionStage<Result<Receipt>> write) {
        var receipt = ok(write);
        ok(runtime.acknowledge(runtime.session(), receipt.key(), Status.OK));
        return receipt;
    }

    private Ref adopt(CandidateView selected, UUID step) {
        var source = selected.source();
        var result = commit(runtime.candidates().adopt(new Write(session, id(), null, null, step),
                new Adoption(selected, "候车厅来信", source.originalFrame(), source.inputs().stream()
                        .map(Link::input).toList(), "审核通过", "按原请求采用")));
        return result.versions().getFirst().saved();
    }

    private UUID changed(Ref output) {
        return ok(runtime.dependencies().impacts(new Window(query(), 0, 50, null), output))
                .items().stream().flatMap(i -> i.causes().stream()).filter(issue -> issue.actual().equals(prop))
                .findFirst().orElseThrow().id();
    }

    private void export(Ref page) throws Exception {
        var service = new ExportPreflightService(runtime.queries(), runtime.resources());
        var range = new PageRange(3, 3);
        var proof = ok(service.preview(session, range));
        assertFalse(proof.sampleRequired());
        assertEquals(page, proof.pages().getFirst().page());
        var accepted = ok(service.confirm(session, range, proof, false));
        var exporter = new ExportService(runtime.platform(), runtime.resources());
        var output = ok(exporter.inspectDefault(session, accepted,
                new PageRenderProfile(144, 224, 8, 6, 18, "#FFFFFF", 12, 300)));
        var batch = await(exporter.publish(session, output, Set.of()));
        assertTrue(batch.allPublished());
        assertEquals(144, ImageIO.read(batch.published().getFirst().path().toFile()).getWidth());
    }

    @Test void confirmedSingleImageThroughChangedPropToOfflinePublication() throws Exception {
        var request = preview();
        assertEquals(0, wire.posts.get());
        var candidate = ok(local.generate(request, id()));
        assertTrue(local.verified(setting));
        assertEquals(1, wire.gets.get());
        assertEquals(List.of(shot, role, scene, prop), candidate.source().inputs().stream().map(Link::input).toList());
        for (var text : List.of("邮差背对镜头", "绿色雨衣", "窗外落雪", "纸罩蓝灯", "暮色，逆光"))
            assertTrue(wire.submitted.contains(text) && request.prompt().contains(text));
        assertFalse(wire.submitted.contains("林遥循铃声"));
        assertFalse(wire.submitted.contains("image_url"));
        assertEquals(0, count("generation_archive"));
        var frame = adopt(candidate, null);
        assertEquals(candidate.source(), detail(frame).generation());
        long order = ok(runtime.structures().order(query(), OrderKind.PAGES)).revision();
        var page = commit(runtime.commands().savePage(new Write(session, id(), null,
                new DraftMark(new DraftId(randomUUID()), 0), null), new PageEdit(null, "候车厅",
                PageLayoutModel.single(frame), order, null, null, null, null))).versions().getFirst().saved();

        var updated = EvidenceProbe.text(runtime, session, Kind.PROP, prop, "手灯", "红色灯罩");
        var draw = new StepSpec(randomUUID(), frame, Work.GENERATE, List.of(changed(frame)),
                List.of(shot, role, scene, updated).stream().map(ref -> new Requirement(ref, null)).toList());
        var swap = new StepSpec(randomUUID(), page, Work.REPLACE, List.of(changed(page)),
                List.of(new Requirement(null, draw.id())));
        var plan = commit(runtime.plans().create(new Write(session, id(), null, null, null),
                ok(runtime.plans().preview(query(), List.of(swap, draw))))).objects().getFirst();
        var workflow = runtime.workspace(null).orElseThrow().plans();
        workflow.useReadyCheck(runtime.plans()::generationReady);
        workflow.useFeedbackCheck(runtime.plans()::checkFeedback);
        var generate = entry(View.GENERATE, shot, plan, draw.id());
        var replace = entry(View.PAGE, page, plan, swap.id());
        var next = ok(workflow.preview(local, generate, draft(frame, ok(workflow.read(generate)).selectedLinks())));
        var revised = ok(workflow.generate(local, next, id()));
        assertTrue(wire.submitted.contains("红色灯罩") && !wire.submitted.contains("纸罩蓝灯"));
        assertEquals(Status.FAILED, await(workflow.startPage(replace)).status());
        var v2 = adopt(revised, draw.id());
        assertEquals(frame.asset(), v2.asset());
        assertEquals(2, detail(v2).info().versionNumber());
        var ready = ok(workflow.pageReady(ok(workflow.startPage(replace))));
        var service = new ReplacementService(runtime.queries(), runtime.dependencies(), runtime.commands());
        var drafts = new PageDraftCoordinator(runtime.drafts(), new DraftId(randomUUID()));
        var frozen = service.freeze(drafts, ok(service.loadHints(session, page)), ready.changes(), List.of(), null, "采用新画格");
        assertEquals(Status.OK, frozen.status());
        var saved = commit(service.commit(session, drafts, frozen.value(), id(), swap.id()));
        assertEquals(StepState.DONE, ok(workflow.saved(replace, saved)).step().state());
        var finalPage = saved.versions().getFirst().saved();
        restart();
        ok(runtime.credentials().remove(setting.endpoint()));
        assertEquals(CredentialState.ABSENT, ok(runtime.credentials().status(setting.endpoint())));
        assertEquals(frame, detail(page).effective().getFirst().input());
        assertEquals(v2, detail(finalPage).effective().getFirst().input());
        assertEquals(prop, detail(frame).effective().getLast().input());
        assertEquals(updated, detail(v2).effective().getLast().input());
        assertEquals(candidate.source(), detail(frame).generation());
        assertEquals(revised.source(), detail(v2).generation());
        assertTrue(ok(runtime.plans().get(query(), plan)).ordered().stream().allMatch(s -> s.state() == StepState.DONE));
        export(finalPage);
        assertEquals(2, count("gen_candidate WHERE state='ADOPTED'"));
        assertEquals(2, wire.posts.get());
        assertEquals(2, wire.gets.get());
        assertEquals(1, wire.probes.get());
        try (var paths = Files.walk(root)) {
            for (var file : paths.filter(Files::isRegularFile).toList()) {
                assertFalse(new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.ISO_8859_1)
                        .contains(wire.sampleSecret()), "Reusable credential on disk");
            }
        }
    }

    @Test void failedDownloadResumesOriginalReferenceWithoutAuthorizationOrResending() {
        wire.failDownload = true;
        var preview = preview();
        assertNotEquals(Status.OK, await(local.generate(preview, id())).status());
        assertEquals(1, count("gen_remote_image WHERE instr(source_url,'?')>0"));
        assertEquals(0, count("gen_candidate WHERE state='AVAILABLE'"));
        restart();
        ok(runtime.credentials().remove(setting.endpoint()));
        ok(runtime.platform().configure(new ServiceSetting(new Endpoint(setting.endpoint().id(), Mode.REAL,
                "https://dashscope.aliyuncs.com", "qwen-image-3.0-pro"), false, real().revision())));
        wire.failDownload = false;
        var original = ok(local.download(preview.taskId(), 1));
        var view = ok(local.retain(original.candidateId()));
        assertEquals(setting.endpoint(), view.source().endpoint());
        assertEquals(1, wire.posts.get());
        assertEquals(2, wire.gets.get());
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("gen_candidate WHERE state='AVAILABLE'"));
        assertEquals(1, count("gen_remote_image WHERE instr(source_url,'?')=0 AND fetched_at IS NOT NULL"));
    }

    @Test void sharedHostRequiresANewBindingAndExplicitUnverifiedFirstCall() {
        var prior = preview();
        wire.expectedReceiver = "https://dashscope.aliyuncs.com";
        var receiver = new Endpoint(setting.endpoint().id(), Mode.REAL, wire.expectedReceiver, "wan2.7-image-pro");
        setting = ok(runtime.platform().configure(new ServiceSetting(receiver, true, setting.revision())));
        assertEquals(CredentialState.ABSENT, ok(runtime.credentials().status(receiver)));
        assertNotEquals(Status.OK, await(local.generate(prior, id())).status());
        assertNotEquals(Status.OK, await(local.connections().probe(setting)).status());
        ok(runtime.credentials().set(receiver, wire.sampleSecret().toCharArray()));
        setting = real();
        assertFalse(ok(local.connections().probe(setting)).catalogVerified());
        var first = preview();
        assertFalse(first.capability().catalogVerified());
        assertFalse(local.verified(setting));
        assertEquals(0, wire.posts.get());
        assertEquals(1, wire.probes.get(), "Only the previous workspace host has a catalog");
        assertEquals(receiver, ok(local.generate(first, id())).source().endpoint());
        assertTrue(local.verified(setting));
        assertEquals(1, wire.posts.get());
        assertEquals(1, wire.gets.get());
    }

    @Test void secondWindowRotationRevokesThePreviewAndLateCatalogResponse() {
        var preview = preview();
        var gate = wire.lookup = new CompletableFuture<>();
        var check = local.connections().probe(setting);
        try (var second = start()) {
            ok(second.credentials().set(setting.endpoint(), wire.sampleSecret().toCharArray()));
            gate.complete(null);
            assertNotEquals(Status.OK, await(check).status());
            assertTrue(local.connections().cached(setting).isEmpty());
            assertNotEquals(Status.OK, await(local.generate(preview, id())).status());
            assertEquals(0, wire.posts.get());
            assertEquals(0, count("gen_task"));
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier ready) throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!ready.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "State transition timed out");
            Thread.sleep(10);
        }
    }

    @Test void twoProjectsCanSendAtOnceButCannotDetachWhileSendingOrSavingAnImage() throws Exception {
        try (var second = runtime.projectWindow()) {
            var demo = DemoProject.seed(second, root.resolve("另一项目"));
            var other = local(second);
            ok(other.connections().probe(setting));
            var otherShot = ok(second.queries().detail(new Query(demo.session(), randomUUID()), demo.frame()))
                    .effective().getFirst().input();
            var location = new Location(View.GENERATE, demo.session(), otherShot.asset(), otherShot,
                    null, null, null, null, null, null, null, null);
            var secondDraft = ok(other.preview(location, draft(null, List.of())));
            var firstDraft = preview();
            var firstId = id();
            var post = wire.inference = new CompletableFuture<>();
            var get = wire.download = new CompletableFuture<>();
            var firstCall = local.generate(firstDraft, firstId);
            var secondCall = other.generate(secondDraft, id());
            try {
                waitUntil(() -> wire.posts.get() == 2);
                assertNotEquals(Status.OK, await(runtime.close(session)).status());
                assertEquals(session, runtime.session().orElseThrow());
                assertNotEquals(Status.OK, await(local.generate(firstDraft, firstId)).status());
                post.complete(null);
                waitUntil(() -> wire.gets.get() == 2);
                assertNotEquals(Status.OK, await(second.close(demo.session())).status());
                assertEquals(demo.session(), second.session().orElseThrow());
                assertEquals(0, count("gen_candidate WHERE state='AVAILABLE'"));
            } finally {
                post.complete(null);
                get.complete(null);
            }
            var first = ok(firstCall);
            var next = ok(secondCall);
            assertEquals(firstDraft.taskId(), first.source().task());
            assertEquals(secondDraft.taskId(), next.source().task());
            assertNotEquals(Status.OK, await(other.view(first.source().candidate())).status());
            assertNotEquals(Status.OK, await(local.view(next.source().candidate())).status());
            assertEquals(1, count("gen_call"));
            ok(second.close(demo.session()));
            var previous = local;
            restart();
            assertNotEquals(Status.OK, await(previous.generate(firstDraft, firstId)).status());
            assertEquals(first.source(), ok(local.view(first.source().candidate())).source());
            assertEquals(2, wire.posts.get());
            assertEquals(2, wire.gets.get());
        }
    }

    @Test void lostReplyCannotStartASecondInferenceEvenAfterReopen() {
        wire.inference = CompletableFuture.failedFuture(new TimeoutException());
        var preview = preview();
        var confirmation = id();
        assertEquals(Status.UNKNOWN, await(local.generate(preview, confirmation)).status());
        assertNotEquals(Status.OK, await(local.generate(preview, confirmation)).status());
        runtime.confirmDetach(() -> CompletableFuture.completedFuture(org.panelweft.core.Results.ok(true)));
        restart();
        assertEquals(TaskState.UNCERTAIN, ok(local.reconcile(session, preview.taskId(), 1)).state());
        assertEquals(1, wire.posts.get());
        assertEquals(0, wire.gets.get());
        runtime.confirmDetach(() -> CompletableFuture.completedFuture(org.panelweft.core.Results.ok(true)));
        ok(runtime.close(session));
    }
}
