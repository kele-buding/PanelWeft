package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.persistence.SqliteProjectStorage;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Real project, file and both sides of the SQLite transaction. Only B's participant is a fixture. */
class CandidateCoordinatorTest {
    @TempDir Path root;
    private final CandidateFixture b = new CandidateFixture();
    private ProjectRuntime runtime;
    private Path project;
    private Session session;
    private Ref role;
    private Ref shot;
    private CandidateService candidates;

    @BeforeEach void start() {
        project = root.resolve("邮局");
        runtime = new ProjectRuntime(root.resolve("索引"), CandidateFixture.migrations(), b);
        candidates = runtime.candidates();
        value(runtime.create(new CreateProject(new ProjectId(randomUUID()), id(), project, "潮汐邮局", null)));
        session = value(runtime.open(null, null, project)).session();
        role = character(null, "圆形袖章");
        var member = new ShotMember(new DraftId(randomUUID()), null, null, new AssetEdit(Kind.SHOT,
                null, null, "眺望", new TextContent("靠近灯塔", "", ""), List.of(), null, null, null));
        shot = saved(value(runtime.structures().saveShots(edit(),
                new ShotOrder(0, List.of(member), List.of(), null))));
    }

    @AfterEach void close() { runtime.close(); }

    private static <T> Result<T> await(CompletionStage<Result<T>> call) {
        return call.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> call) {
        var result = await(call);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static Problem rejected(Code code, CompletionStage<Result<Receipt>> call) {
        var result = await(call);
        assertNotNull(result.problem());
        assertEquals(code, result.problem().code());
        return result.problem();
    }

    private void reopen() {
        value(runtime.close(session));
        session = value(runtime.open(null, null, project)).session();
    }

    private Query query() { return new Query(session, randomUUID()); }
    private Write command() { return new Write(session, id(), null, null, null); }
    private Write confirm(Problem check) { return new Write(session, id(), check.evidence(), null, null); }
    private Write edit() { return new Write(session, id(), null, new DraftMark(new DraftId(randomUUID()), 1), null); }
    private static OperationId id() { return new OperationId(randomUUID()); }
    private static Ref saved(Receipt receipt) { return receipt.versions().getFirst().saved(); }
    private Detail detail(Ref ref) { return value(runtime.queries().detail(query(), ref)); }

    private Ref character(Ref base, String description) {
        return saved(value(runtime.commands().save(edit(), new AssetEdit(Kind.CHARACTER,
                base, base == null ? null : 0L, "林遥", new TextContent(description, "", ""),
                List.of(), null, null, null))));
    }

    private PreparedImage prepare(int color) throws Exception {
        var image = new BufferedImage(24, 18, BufferedImage.TYPE_INT_RGB);
        image.setRGB(8, 9, color);
        var file = root.resolve(color + ".png");
        assertTrue(ImageIO.write(image, "png", file.toFile()));
        return value(runtime.resources().prepare(session, file));
    }

    private Ref frame() throws Exception {
        var ready = prepare(1);
        return saved(value(runtime.commands().importImage(command(), new ImportImage(randomUUID(), Kind.FRAME,
                ready.image().id(), ready.preparation(), "海堤", null, null, true))));
    }

    private Ref revise(Ref base, int color) throws Exception {
        var ready = prepare(color);
        return saved(value(runtime.commands().save(edit(), new AssetEdit(Kind.FRAME, base, 0L, "海堤",
                new ImageContent(ready.image().id()), List.of(), ready.preparation(), null, null))));
    }

    private record Sample(CandidateView view, Incoming incoming) {
        Adoption adopt() { return adopt(view.source().originalFrame(), view.source().inputs().getLast().input()); }
        Adoption adopt(Ref frame, Ref character) {
            return new Adoption(view, "海堤", frame, List.of(view.source().shot(), character), "实用模型", "选定构图");
        }
        Cleanup cleanup() { return new Cleanup(incoming.candidate(), view.image(), view.revision()); }
    }

    private Sample sample(Ref original, int color) throws Exception {
        var ready = prepare(color);
        var inputs = List.of(new Link(shot, Use.SOURCE, "远景", null, null, null),
                new Link(role, Use.CHARACTER, "邮差", "袖章", null, null));
        var source = new GenerationSource(new TaskId(randomUUID()), 1, new CandidateId(randomUUID()),
                new Endpoint(randomUUID(), Mode.MOCK, null, "offline"), shot, inputs, original, "潮水退去",
                new Parameters(1, 24, 18, null), Instant.now());
        var view = new CandidateView(source, ready.image().id(), 3);
        b.expect(view);
        return new Sample(view, new Incoming(source.task(), 1, 1, source.candidate(), view.image(), ready.preparation()));
    }

    private int count(String tableAndFilter) {
        return SqliteProjectStorage.inspect(project, () -> sql().query(
                "SELECT COUNT(*) FROM " + tableAndFilter, row -> row.getInt(1)).getFirst());
    }

    private void counts(int retained, int adopted) {
        assertEquals(retained, count("test_candidate"));
        assertEquals(adopted, count("test_candidate WHERE version IS NOT NULL"));
        assertEquals(adopted, count("generation_archive"));
        assertEquals(adopted, count("asset_version WHERE origin='GENERATED'"));
        assertEquals(adopted, count("operation o JOIN receipt r ON r.op=o.seq WHERE action='ADOPT'"));
        assertEquals(retained, count("operation o JOIN receipt r ON r.op=o.seq WHERE action='RETAIN'"));
        assertEquals(retained - adopted, count("resource_hold WHERE purpose='CANDIDATE'"));
    }

    @ParameterizedTest @ValueSource(ints = {2, 3})
    void k08K13S04S19SharedResourceOnlyTheChosenCandidateCommitsAndReplaysAfterRestart(int total)
            throws Exception {
        var first = sample(null, 4);
        var second = sample(null, 4);
        assertEquals(first.view().image(), second.view().image());
        var notices = new CopyOnWriteArrayList<Event>();
        var latch = new CountDownLatch(total + 3);
        var retain = command();
        var adopt = command();
        Receipt result;
        try (var subscription = runtime.events().subscribe(runtime.session(),
                Set.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED, Topic.CANDIDATE_CHANGED),
                e -> { notices.add(e); latch.countDown(); })) {
            var registered = value(candidates.retain(retain, first.incoming()));
            assertEquals(registered, value(candidates.retain(retain, first.incoming())));
            rejected(Code.OPERATION_MISMATCH, candidates.retain(retain, second.incoming()));
            value(candidates.retain(command(), second.incoming()));
            if (total == 3) value(candidates.retain(command(), sample(null, 12).incoming()));
            counts(total, 0);
            assertEquals(total, count("preparation WHERE state='CONSUMED'"));
            var one = candidates.adopt(adopt, second.adopt());
            var two = candidates.adopt(adopt, second.adopt());
            var outcomes = List.of(await(one), await(two));
            assertTrue(outcomes.stream().allMatch(r -> r.status() == Status.OK || r.status() == Status.UNKNOWN));
            result = outcomes.stream().map(Result::value).filter(Objects::nonNull).findFirst().orElseThrow();
            assertEquals(result, value(candidates.adopt(adopt, second.adopt())));
            rejected(Code.OPERATION_MISMATCH, candidates.adopt(adopt, first.adopt()));
            rejected(Code.STATE_CONFLICT, candidates.adopt(command(), second.adopt()));
            rejected(Code.STATE_CONFLICT, candidates.clean(command(), second.cleanup()));
            rejected(Code.STATE_CONFLICT, candidates.clean(command(), first.cleanup()));
            assertTrue(latch.await(10, TimeUnit.SECONDS));
            assertEquals(total + 3, notices.size());
            assertEquals(total + 1, notices.stream().filter(e -> e.topic() == Topic.CANDIDATE_CHANGED).count());
            assertEquals(1, notices.stream().filter(e -> e.topic() == Topic.VERSION_CREATED).count());
            counts(total, 1);
            assertEquals(0, count("operation WHERE action='CLEAN'"));
        }
        // Simulate losing the original response and failing to acknowledge. A new runtime discovers the same key.
        assertEquals(Code.STATE_CONFLICT, await(runtime.acknowledge(runtime.session(), result.key(), Status.FAILED))
                .problem().code());
        runtime.close();
        runtime = new ProjectRuntime(root.resolve("索引"), CandidateFixture.migrations(), null);
        session = value(runtime.open(null, null, project)).session();
        var pending = value(runtime.pending(runtime.session())).stream().filter(p -> p.key().equals(result.key()))
                .findFirst().orElseThrow();
        assertEquals(second.incoming().candidate(), pending.candidate());
        assertEquals(second.incoming().task().value(), pending.subject());
        assertEquals(second.view().image(), pending.resource());
        assertEquals(result, value(runtime.commands().receipt(query(), pending.key())).outcome().value());
        var replay = new Write(session, adopt.id(), null, null, null);
        assertEquals(result, value(runtime.candidates().adopt(replay, second.adopt())));
        rejected(Code.SESSION_INVALID, runtime.candidates().adopt(adopt, second.adopt()));
        rejected(Code.STATE_CONFLICT, runtime.candidates().adopt(command(), first.adopt()));
        var exact = saved(result);
        var detail = detail(exact);
        assertEquals(second.view().source(), detail.generation());
        assertEquals(Origin.GENERATED, detail.info().origin());
        assertEquals(second.view().source().inputs(), detail.original());
        var history = value(runtime.versions().history(new Window(query(), 0, 10, null), exact.asset())).items();
        assertEquals("实用模型", history.getFirst().sourceNote());
        assertEquals("选定构图", history.getFirst().changeNote());
        counts(total, 1);
        var revision = revise(exact, 9);
        var restored = saved(value(runtime.versions().restore(command(), revision, exact, 0)));
        reopen();
        assertEquals(second.view().source(), detail(restored).generation());
        assertEquals(exact, detail(restored).info().restoredFrom());
    }

    @ParameterizedTest @ValueSource(strings = {"input", "frame", "both"})
    void s08AllDifferencesBindTheOriginalSourceAndRecheckWhenEitherSideChangesAgain(String kind)
            throws Exception {
        var original = frame();
        var visible = new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, original)));
        var page = saved(value(runtime.commands().savePage(edit(), new PageEdit(null, "灯塔", visible, 0L,
                null, null, null, null))));
        var sample = sample(original, 8);
        value(candidates.retain(command(), sample.incoming()));
        var input = kind.equals("frame") ? role : character(role, "蓝色");
        var target = kind.equals("input") ? original : revise(original, 7);
        var write = command();
        rejected(Code.OPERATION_MISMATCH, candidates.adopt(command(), sample.adopt(target, input)));
        var first = rejected(Code.VERSION_CONFLICT, candidates.adopt(write, sample.adopt()));
        assertEquals(kind.equals("both") ? 2 : 1, first.differences().size());
        assertEquals(first, rejected(Code.VERSION_CONFLICT, candidates.adopt(write, sample.adopt())));
        assertEquals(write.id(), first.evidence().prior());
        rejected(Code.OPERATION_MISMATCH, candidates.adopt(confirm(first), sample.adopt()));
        rejected(Code.OPERATION_MISMATCH, candidates.adopt(write, sample.adopt(target, input)));
        var current = character(input, "绿色");
        var second = rejected(Code.VERSION_CONFLICT, candidates.adopt(confirm(first), sample.adopt(target, input)));
        assertTrue(second.differences().contains(new Change(role, current)));
        if (!target.equals(original)) assertTrue(second.differences().contains(new Change(original, target)));
        assertNotEquals(first.evidence(), second.evidence());
        counts(1, 0);
        reopen();
        var result = value(candidates.adopt(confirm(second), sample.adopt(target, current)));
        var version = saved(result);
        assertEquals(target.asset(), version.asset());
        reopen();
        assertEquals(sample.view().source(), detail(version).generation());
        assertEquals(role, detail(version).effective().getLast().input());
        assertTrue(value(runtime.queries().summary(query(), version.asset())).problems().contains(IssueKind.CHANGED));
        assertEquals(visible, detail(page).content());
        assertEquals(page, detail(page).info().current());
        counts(1, 1);
    }

    @ParameterizedTest @ValueSource(strings = {"asset", "missing", "self", "removed", "prompt", "task", "resource"})
    void reopeningRejectsMismatchedOriginalAndRestoredGenerationEvidence(String fault) throws Exception {
        var original = frame();
        var item = sample(original, 8);
        value(candidates.retain(command(), item.incoming()));
        var adopted = saved(value(candidates.adopt(command(), item.adopt())));
        var revision = revise(adopted, 9);
        var restored = saved(value(runtime.versions().restore(command(), revision, adopted, 0)));
        reopen();
        assertEquals(item.view().source(), detail(restored).generation());
        value(runtime.close(session));
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project.resolve("panelweft.sqlite").toUri())) {
            if (fault.equals("resource")) {
                try (var update = db.prepareStatement("""
                        UPDATE asset_version SET resource_id=(SELECT resource_id FROM asset_version WHERE id=?) WHERE id=?""")) {
                    update.setString(1, revision.version().value().toString());
                    update.setString(2, restored.version().value().toString());
                    assertEquals(1, update.executeUpdate());
                }
            } else {
                var target = fault.equals("task") || fault.equals("prompt") ? restored : adopted;
                var field = switch (fault) {
                    case "asset" -> "$.originalFrame.asset.value";
                    case "missing", "self" -> "$.originalFrame.version.value";
                    case "removed" -> "$.originalFrame";
                    case "prompt" -> "$.prompt";
                    case "task" -> "$.task.value";
                    default -> throw new AssertionError(fault);
                };
                var replacement = switch (fault) {
                    case "asset" -> role.asset().value().toString();
                    case "self" -> adopted.version().value().toString();
                    case "removed" -> null;
                    case "prompt" -> "潮水涨起";
                    default -> randomUUID().toString();
                };
                try (var update = db.prepareStatement("""
                        UPDATE generation_archive SET snapshot=json_set(snapshot,?,?) WHERE version_id=?""")) {
                    update.setString(1, field);
                    update.setString(2, replacement);
                    update.setString(3, target.version().value().toString());
                    assertEquals(1, update.executeUpdate());
                }
            }
        }
        assertEquals(Status.FAILED, await(runtime.open(null, null, project)).status());
        assertTrue(runtime.session().isEmpty());
    }

    @Test void duplicateNamesAndStaleInputsRequireOneConfirmationBoundToEveryField() throws Exception {
        var sameName = frame();
        var item = sample(null, 6);
        value(candidates.retain(command(), item.incoming()));
        var next = character(role, "换装");
        var check = rejected(Code.VERSION_CONFLICT, candidates.adopt(command(), item.adopt()));
        assertEquals(List.of(sameName), check.matches());
        assertEquals(List.of(new Change(role, next)), check.differences());
        var proposed = item.adopt(null, next);
        var changed = new Adoption(item.view(), proposed.name(), null, proposed.observedInputs(),
                "擅改备注", proposed.changeNote());
        rejected(Code.OPERATION_MISMATCH, candidates.adopt(confirm(check), changed));
        var forged = new Write(session, id(), new Evidence(check.evidence().prior(), randomUUID()), null, null);
        rejected(Code.OPERATION_MISMATCH, candidates.adopt(forged, proposed));
        var updated = revise(sameName, 3);
        var refreshed = rejected(Code.DUPLICATE_NAME, candidates.adopt(confirm(check), proposed));
        assertEquals(List.of(updated), refreshed.matches());
        assertEquals(check.differences(), refreshed.differences());
        var accepted = value(candidates.adopt(confirm(refreshed), proposed));
        assertNotEquals(updated.asset(), saved(accepted).asset());
        assertEquals(item.view().source(), detail(saved(accepted)).generation());
        counts(1, 1);
    }

    @Test void sameAttemptCannotClaimAnotherCandidateOrAdoptUnderAnotherTask() throws Exception {
        var first = sample(null, 6);
        value(candidates.retain(command(), first.incoming()));
        var second = sample(null, 7);
        var existing = first.incoming();
        var duplicate = new Incoming(existing.task(), existing.attempt(), 1, second.incoming().candidate(),
                second.incoming().image(), second.incoming().preparation());
        rejected(Code.STATE_CONFLICT, candidates.retain(command(), duplicate));
        var original = first.view().source();
        var fabricated = new GenerationSource(new TaskId(randomUUID()), 1, existing.candidate(), original.endpoint(),
                shot, original.inputs(), null, original.prompt(), original.sent(), original.confirmedAt());
        var falseIdentity = new CandidateView(fabricated, existing.image(), first.view().revision());
        b.expect(falseIdentity); // Even a mistaken B implementation must not bypass the original retain evidence.
        rejected(Code.STATE_CONFLICT, candidates.adopt(command(), new Adoption(falseIdentity, "海堤", null,
                List.of(shot, role), null, null)));
        counts(1, 0);
        assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NULL"));
    }

    @Test void j13RollbackAfterAttachAndAfterLinkThenRetrySameImage() throws Exception {
        var item = sample(null, 3);
        b.rejectAttach = true;
        rejected(Code.PERSISTENCE_ERROR, candidates.retain(command(), item.incoming()));
        counts(0, 0);
        assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NULL"));
        b.rejectAttach = false;
        value(candidates.retain(command(), item.incoming()));
        b.rejectLink = true;
        var write = command();
        var failure = rejected(Code.PERSISTENCE_ERROR, candidates.adopt(write, item.adopt()));
        counts(1, 0);
        assertEquals(0, count("resource_hold WHERE purpose='PENDING'"));
        b.rejectLink = false;
        assertEquals(failure, rejected(Code.PERSISTENCE_ERROR, candidates.adopt(write, item.adopt())));
        reopen();
        value(candidates.adopt(command(), item.adopt()));
        counts(1, 1);
    }

    @ParameterizedTest @ValueSource(strings = {"resource_hold", "generation_archive", "test_candidate"})
    void j13SqliteFaultsRollBackBothParticipants(String table) throws Exception {
        var item = sample(null, 7);
        // Install a fault only in this disposable project's database, outside business callbacks.
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + project.resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            var fault = switch (table) {
                case "test_candidate" -> "AFTER UPDATE OF version ON test_candidate";
                case "resource_hold" -> "AFTER INSERT ON resource_hold WHEN NEW.purpose='CANDIDATE'";
                default -> "AFTER INSERT ON generation_archive";
            };
            statement.execute("CREATE TRIGGER fault " + fault + " BEGIN SELECT RAISE(ABORT,'interrupt'); END");
            if (table.equals("resource_hold")) {
                rejected(Code.PERSISTENCE_ERROR, candidates.retain(command(), item.incoming()));
                counts(0, 0);
                assertEquals(1, count("preparation WHERE state='HELD' AND locked_op IS NULL"));
            } else {
                value(candidates.retain(command(), item.incoming()));
                rejected(Code.PERSISTENCE_ERROR, candidates.adopt(command(), item.adopt()));
                counts(1, 0);
            }
            statement.execute("DROP TRIGGER fault");
        }
        if (table.equals("resource_hold")) value(candidates.retain(command(), item.incoming()));
        value(candidates.adopt(command(), item.adopt()));
        counts(1, 1);
    }

    @Test void k18CancelledLateResultWrongCandidateRevisionMissingImageAndInvalidInputsFailClosed()
            throws Exception {
        var item = sample(null, 4);
        b.cancelled = true;
        rejected(Code.STATE_CONFLICT, candidates.retain(command(), item.incoming()));
        counts(0, 0);
        b.cancelled = false;
        value(candidates.retain(command(), item.incoming()));
        var changed = new CandidateView(item.view().source(), item.view().image(), 1);
        var wrong = new Adoption(changed, "海堤", null, List.of(shot, role), null, null);
        rejected(Code.STATE_CONFLICT, candidates.adopt(command(), wrong));
        var incomplete = new GenerationSource(item.incoming().task(), 1, item.incoming().candidate(),
                item.view().source().endpoint(), shot, List.of(), null, "海", new Parameters(1, null, null, null),
                Instant.now());
        var invalid = new CandidateView(incomplete, item.view().image(), item.view().revision());
        b.expect(invalid);
        rejected(Code.INVALID_ARGUMENT, candidates.adopt(command(),
                new Adoption(invalid, "海堤", null, List.of(), null, null)));
        b.expect(item.view());
        Path managed = project.resolve("resources").resolve(item.view().image().value().toString());
        var backup = Files.readAllBytes(managed);
        Files.delete(managed);
        rejected(Code.RESOURCE_UNREADABLE, candidates.adopt(command(), item.adopt()));
        counts(1, 0);
        Files.write(managed, backup);
        value(candidates.adopt(command(), item.adopt()));
        counts(1, 1);
    }

    @Test void unknownIsOnlyReconciledUnderExclusiveRecoveryAndNeverAutomaticallyRetried() throws Exception {
        var item = sample(null, 5);
        value(candidates.retain(command(), item.incoming()));
        var write = command();
        b.uncertain = true;
        rejected(Code.PENDING, candidates.adopt(write, item.adopt()));
        b.uncertain = false;
        rejected(Code.PENDING, candidates.adopt(write, item.adopt()));
        rejected(Code.STATE_CONFLICT, candidates.adopt(command(), item.adopt()));
        assertEquals(1, count("resource_hold WHERE purpose='PENDING'"));
        counts(1, 0);
        reopen();
        var outcome = value(runtime.commands().receipt(query(), new OpKey(session.project(), Action.ADOPT,
                write.id()))).outcome();
        assertEquals(Code.PERSISTENCE_ERROR, outcome.problem().code());
        assertEquals(0, count("resource_hold WHERE purpose='PENDING'"));
        counts(1, 0);
        value(candidates.adopt(command(), item.adopt()));
        counts(1, 1);
    }
}
