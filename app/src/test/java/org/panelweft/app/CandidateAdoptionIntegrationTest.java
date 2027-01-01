package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.candidate.CandidateAdoption.Delivery;
import org.panelweft.generation.candidate.CandidateAdoption.Review;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.GenerationDraft;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Actual mock image, Core registration, adoption, delivery and project reopen in disposable SQLite projects. */
class CandidateAdoptionIntegrationTest {
    @TempDir Path home;
    private Path project;
    private ProjectRuntime runtime;
    private Session session;
    private ProjectTxSupport transactions;
    private CandidateAdoption service;
    private Ref shot;
    private Ref role;

    @BeforeEach void setup() {
        project = home.resolve("雨夜");
        open(true);
        role = character(null, "圆形袖章");
        var shotEdit = new AssetEdit(Kind.SHOT, null, null, "灯塔", new TextContent("邮差眺望远方", "", ""),
                List.of(), null, null, null);
        var member = new ShotMember(new DraftId(randomUUID()), null, null, shotEdit);
        shot = saved(value(runtime.structures().saveShots(edit(), new ShotOrder(0, List.of(member), List.of(), null))));
    }

    private void open(boolean first) {
        if (!first) runtime.close();
        runtime = ProjectRuntime.assemble(home.resolve("目录"), new GenerationModule() {
            private final ProjectGeneration delegate = new ProjectGeneration();
            @Override public List<Migration> migrations() { return delegate.migrations(); }
            @Override public CandidateParticipant participant() { return delegate.participant(); }
            @Override public GenerationPort connect(Services services) {
                transactions = new ProjectTxSupport(services.transactions());
                return delegate.connect(services);
            }
        });
        if (first) value(runtime.create(new CreateProject(new ProjectId(randomUUID()), id(), project, "雨夜", null)));
        session = value(runtime.open(null, null, project)).session();
        service = service(runtime.candidates());
    }

    private CandidateAdoption service(CandidateService candidates) {
        return new CandidateAdoption(session, new GenerationRepository(), transactions, runtime.queries(),
                runtime.commands(), runtime.resources(), candidates, runtime);
    }

    @AfterEach void close() { if (runtime != null) runtime.close(); }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> stage) {
        var reply = await(stage);
        assertEquals(Status.OK, reply.status(), () -> reply.problem().code() + " " + reply.problem().message());
        return reply.value();
    }

    private static OperationId id() { return new OperationId(randomUUID()); }
    private Write edit() { return new Write(session, id(), null, new DraftMark(new DraftId(randomUUID()), 1), null); }
    private Query query() { return new Query(session, randomUUID()); }
    private static Ref saved(Receipt receipt) { return receipt.versions().getFirst().saved(); }
    private Detail detail(Ref ref) { return value(runtime.queries().detail(query(), ref)); }

    private Ref character(Ref previous, String text) {
        return saved(value(runtime.commands().save(edit(), new AssetEdit(Kind.CHARACTER,
                previous, previous == null ? null : 0L, "林遥", new TextContent(text, "", ""),
                List.of(), null, null, null))));
    }

    private Ref retouch(Ref frame, int color) throws Exception {
        var file = home.resolve("手修.png");
        var image = new BufferedImage(24, 18, BufferedImage.TYPE_INT_RGB);
        image.setRGB(8, 9, color);
        assertTrue(ImageIO.write(image, "png", file.toFile()));
        var ready = value(runtime.resources().prepare(session, file));
        return saved(value(runtime.commands().save(edit(), new AssetEdit(Kind.FRAME, frame, 0L, "堤岸",
                new ImageContent(ready.image().id()), List.of(), ready.preparation(), null, "手修"))));
    }

    private Review generate(Ref frame) {
        var entry = new Location(View.GENERATE, session, shot.asset(), shot, null, null, null, null, null, null, null, null);
        var draft = new GenerationDraft(new TaskId(randomUUID()),
                List.of(new Link(role, Use.CHARACTER, "邮差", null, null, null)), frame, "雨中灯塔",
                new Parameters(1, null, null, null), LocalGeneration.MOCK.endpoint().id());
        var module = runtime.localGeneration().orElseThrow();
        var preview = value(module.execute(session, local -> local.preview(entry, draft)));
        var candidate = value(module.execute(session, local -> local.generate(preview, id())));
        var review = value(service.review(candidate.source().candidate()));
        assertEquals(candidate, review.view());
        assertNull(review.blocked());
        assertEquals(CandidateRecord.State.AVAILABLE, review.row().state());
        return review;
    }

    private Delivery adopt(Review review) {
        return await(service.adopt(review, "堤岸", "确认构图"));
    }

    private Ref delivered(Delivery result) {
        var outcome = result.outcome();
        assertEquals(Status.OK, outcome.status(), () -> outcome.problem().message());
        assertTrue(await(service.acknowledge(result)));
        return saved(outcome.value());
    }

    private int count(String tableAndWhere) {
        return SqliteProjectStorage.inspect(project, () -> sql().query("SELECT COUNT(*) FROM " + tableAndWhere,
                row -> row.getInt(1)).getFirst());
    }

    private void ddl(String sql) throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project.resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            statement.execute(sql);
        }
    }

    private void versions(int total) {
        assertEquals(total, count("asset_version WHERE origin='GENERATED'"));
        assertEquals(total, count("gen_candidate WHERE state='ADOPTED'"));
        assertEquals(total, count("generation_archive"));
        assertEquals(total, count("receipt r JOIN operation o ON r.op=o.seq WHERE action='ADOPT'"));
    }

    @Test void newFrameAndRedrawKeepBothOriginalSourcesAndRejectedImageAcrossRestart() throws Exception {
        var first = generate(null);
        var frame1 = delivered(adopt(first));
        var redraw = generate(frame1);
        var frame2 = delivered(adopt(redraw));
        var other = generate(null);
        value(service.reject(other));
        assertEquals(Status.FAILED, adopt(other).outcome().status());
        versions(2);
        open(false);
        assertEquals(frame1.asset(), frame2.asset());
        assertEquals(frame2, detail(frame1).info().current());
        assertEquals(first.view().source(), detail(frame1).generation());
        assertEquals(redraw.view().source(), detail(frame2).generation());
        assertEquals("确认构图", detail(frame2).info().changeNote());
        assertEquals(frame1, value(service.review(first.row().candidateId())).adopted());
        var rejected = value(service.review(other.row().candidateId()));
        assertEquals(CandidateRecord.State.REJECTED, rejected.row().state());
        assertEquals(other.view().source(), rejected.view().source());
        try (var handle = value(runtime.resources().acquire(query(),
                new ReadImage(rejected.view().image(), ReadUse.ORIGINAL, null, null, null)));
             var stream = handle.stream()) {
            assertNotNull(ImageIO.read(stream));
        }
        assertEquals(3, count("gen_call"));
        assertEquals(1, count("resource_hold WHERE purpose='CANDIDATE'"));
        versions(2);
    }

    @ParameterizedTest @ValueSource(strings = {"input", "frame", "both"})
    void checkPreservesOriginalVersionsAndEvenASecondChangeRequiresNewEvidence(String change) throws Exception {
        var frame1 = delivered(adopt(generate(null)));
        var redraw = generate(frame1);
        boolean inputChanged = !change.equals("frame");
        boolean frameChanged = !change.equals("input");
        if (inputChanged) character(role, "菱形袖章");
        var current = frameChanged ? retouch(frame1, 1) : frame1;
        var latest = value(service.review(redraw.row().candidateId()));
        assertEquals(frameChanged, latest.comparisons().stream().anyMatch(row -> row.target()
                && row.state().equals("原稿变化") && row.now().equals("V2")));
        assertEquals(inputChanged, latest.comparisons().stream().anyMatch(row -> !row.target()
                && row.name().contains("林遥") && row.before().equals("V1") && row.now().equals("V2")));
        var first = adopt(redraw);
        assertEquals(Status.CHECK, first.outcome().status());
        assertTrue(first.canReconfirm());
        assertEquals(change.equals("both") ? 2 : 1, first.outcome().problem().differences().size());
        assertEquals(frameChanged, first.comparisons().stream().anyMatch(CandidateAdoption.Comparison::target));
        assertEquals(Status.FAILED, await(service.reconfirm(first)).outcome().status());
        assertTrue(await(service.acknowledge(first)));
        var updated = retouch(current, 2);
        var second = await(service.reconfirm(first));
        assertEquals(Status.CHECK, second.outcome().status());
        assertTrue(second.canReconfirm());
        assertNotEquals(first.key(), second.key());
        assertEquals(updated, second.comparisons().stream().filter(CandidateAdoption.Comparison::target)
                .findFirst().orElseThrow().current());
        assertTrue(await(service.acknowledge(second)));
        versions(1);
        var last = await(service.reconfirm(second));
        var saved = delivered(last);
        assertNotEquals(second.key(), last.key());
        assertEquals(frame1.asset(), saved.asset());
        assertEquals(redraw.view().source(), detail(saved).generation());
        assertEquals(role, detail(saved).original().getLast().input());
        assertEquals("手修", detail(updated).info().changeNote());
        assertEquals(2, count("gen_call"));
        versions(2);
    }

    @Test void duplicateNameRequiresExplicitAcknowledgementAndAnotherConfirmation() {
        delivered(adopt(generate(null)));
        var next = generate(null);
        var check = adopt(next);
        assertEquals(Code.DUPLICATE_NAME, check.outcome().problem().code());
        assertEquals("同名画格", check.comparisons().getFirst().state());
        assertTrue(await(service.acknowledge(check)));
        versions(1);
        // Closing the confirmation panel leaves an available candidate and no new version.
        assertNull(value(service.review(next.row().candidateId())).blocked());
        versions(1);
        delivered(await(service.reconfirm(check)));
        versions(2);
    }

    @Test void disabledCharacterBlocksStaleReviewWithoutCreatingAnOperation() {
        var review = generate(null);
        var usage = value(runtime.dependencies().usage(query(), role.asset()));
        value(runtime.versions().setActive(new Write(session, id(), null, null, null),
                role, true, false, usage.revision()));
        var fresh = value(service.review(review.row().candidateId()));
        assertTrue(fresh.blocked().contains("林遥"));
        assertTrue(fresh.blocked().contains("停用"));
        assertEquals(Status.FAILED, adopt(review).outcome().status());
        assertEquals(0, count("operation WHERE action='ADOPT'"));
        versions(0);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void damagedOrMissingOriginalAfterReviewBlocksAdoption(boolean missing) throws Exception {
        var review = generate(null);
        var path = project.resolve(SqliteProjectStorage.inspect(project, () -> sql().query(
                "SELECT rel_path FROM resource WHERE id=?", row -> row.getString(1),
                review.view().image().value().toString()).getFirst()));
        if (missing) Files.delete(path);
        else Files.writeString(path, "broken");
        assertEquals(Status.FAILED, adopt(review).outcome().status());
        assertTrue(value(service.review(review.row().candidateId())).blocked().contains("原图"));
        versions(0);
    }

    @Test void linkAndAcknowledgementFaultsOnlyRetryTheLocalAction() throws Exception {
        var review = generate(null);
        ddl("""
                CREATE TRIGGER link_fault BEFORE UPDATE OF state ON gen_candidate
                WHEN NEW.state='ADOPTED' BEGIN SELECT RAISE(ABORT,'link'); END""");
        var rejected = adopt(review);
        assertEquals(Status.FAILED, rejected.outcome().status());
        assertTrue(await(service.acknowledge(rejected)));
        assertEquals(review.row(), value(service.review(review.row().candidateId())).row());
        versions(0);
        ddl("DROP TRIGGER link_fault");
        var success = adopt(review);
        assertNotEquals(rejected.key(), success.key());
        assertEquals(Status.OK, success.outcome().status());
        ddl("""
                CREATE TRIGGER ack_fault BEFORE UPDATE OF delivered ON operation
                WHEN NEW.action='ADOPT' BEGIN SELECT RAISE(ABORT,'ack'); END""");
        assertFalse(await(service.acknowledge(success)));
        assertEquals(success.key(), value(service.review(review.row().candidateId())).pending());
        ddl("DROP TRIGGER ack_fault");
        assertTrue(await(service.acknowledge(success)));
        assertNull(value(service.review(review.row().candidateId())).pending());
        assertEquals(1, count("gen_call"));
        versions(1);
    }

    private abstract static class AdoptionOnly implements CandidateService {
        @Override public CompletionStage<Result<Receipt>> retain(Write write, Incoming item) {
            throw new AssertionError("unexpected retain");
        }
        @Override public CompletionStage<Result<Receipt>> clean(Write write, Cleanup item) {
            throw new AssertionError("unexpected clean");
        }
    }

    @Test void lostReplySurvivesARealRestartAndRepeatedLookupCannotCreateAnotherVersion() {
        var review = generate(null);
        var original = runtime.candidates();
        service = service(new AdoptionOnly() {
            @Override public CompletionStage<Result<Receipt>> adopt(Write write, Adoption item) {
                return original.adopt(write, item).thenApply(result -> {
                    assertEquals(Status.OK, result.status());
                    throw new IllegalStateException("lost reply");
                });
            }
        });
        var lost = adopt(review);
        assertEquals(Status.UNKNOWN, lost.outcome().status());
        assertFalse(await(service.acknowledge(lost)));
        assertEquals(Status.FAILED, adopt(review).outcome().status());
        versions(1);
        open(false);
        assertEquals(Status.FAILED, adopt(review).outcome().status());
        var current = value(service.review(review.row().candidateId()));
        assertEquals(lost.key(), current.pending());
        var a = await(service.reconcile(current));
        var b = await(service.reconcile(current));
        assertEquals(a.outcome(), b.outcome());
        assertEquals(current.adopted(), delivered(b));
        assertNull(value(service.review(review.row().candidateId())).pending());
        versions(1);
        assertEquals(1, count("gen_call"));
        assertEquals(1, count("operation WHERE action='ADOPT'"));
    }

    @Test void inboxOnlyRoutesAnUndeliveredAdoptionToItsOriginalCandidateInTheReopenedSession() {
        var original = generate(null);
        var delivery = adopt(original);
        assertEquals(Status.OK, delivery.outcome().status());
        var previous = session;
        open(false);
        assertNotEquals(previous, session);
        var item = value(runtime.projects().pending(runtime.session())).stream()
                .filter(op -> op.key().equals(delivery.key())).findFirst().orElseThrow();
        assertTrue(PendingPanel.BusinessRoute.owns(item.key().action()));
        assertFalse(PendingPanel.BusinessRoute.owns(Action.RETAIN));
        var foreign = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
        assertEquals(Code.SESSION_INVALID, await(PendingPanel.BusinessRoute.resolve(foreign, item, null)).problem().code());
        var target = value(PendingPanel.BusinessRoute.resolve(session, item, null));
        assertEquals(View.CANDIDATE, target.view());
        assertEquals(session, target.session());
        assertEquals(original.row().taskId(), target.task());
        assertEquals(original.row().candidateId(), target.candidate());
        assertNull(await(RouteChecks.check(runtime, target)));
        var review = value(service.review(target.candidate()));
        assertEquals(item.key(), review.pending());
        var result = await(service.reconcile(review));
        assertEquals(delivery.outcome(), result.outcome());
        assertEquals(item.key(), value(service.review(target.candidate())).pending());
        assertEquals(review.adopted(), delivered(result));
        assertNull(value(service.review(target.candidate())).pending());
        versions(1);
    }

    @Test void concurrentConfirmationAndMissingReceiptBeforeAcceptanceNeverReleaseTheOriginalIntent() {
        var review = generate(null);
        var started = new CompletableFuture<Write>();
        var accept = new CompletableFuture<Void>();
        var original = runtime.candidates();
        var calls = new AtomicInteger();
        service = service(new AdoptionOnly() {
            @Override public CompletionStage<Result<Receipt>> adopt(Write write, Adoption item) {
                calls.incrementAndGet();
                started.complete(write);
                return accept.thenCompose(ignored -> original.adopt(write, item));
            }
        });
        var first = service.adopt(review, "堤岸", "确认构图");
        try {
            var key = new OpKey(session.project(), Action.ADOPT, await(started).id());
            assertEquals(Status.FAILED, adopt(review).outcome().status());
            assertEquals(Status.FAILED, await(service.reject(review)).status());
            var lookup = await(service.reconcile(review));
            assertEquals(Status.UNKNOWN, lookup.outcome().status());
            assertEquals(key, lookup.key());
            assertEquals(1, calls.get());
            versions(0);
        } finally {
            accept.complete(null);
        }
        delivered(await(first));
        assertEquals(Status.FAILED, adopt(review).outcome().status());
        versions(1);
    }

    @Test void differentServiceInstancesRacingForOneCandidateCommitAtMostOneVersion() {
        var review = generate(null);
        var other = service(runtime.candidates());
        var a = service.adopt(review, "堤岸", "第一窗口");
        var b = other.adopt(review, "灯塔", "第二窗口");
        var outcomes = List.of(await(a).outcome(), await(b).outcome());
        assertEquals(1, outcomes.stream().filter(result -> result.status() == Status.OK).count());
        assertEquals(1, count("gen_call"));
        versions(1);
    }
}
