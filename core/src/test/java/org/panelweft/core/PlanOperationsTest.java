package org.panelweft.core;

import java.awt.image.BufferedImage;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.panelweft.api.*;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.api.StepState.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

class PlanOperationsTest extends StructureFixture {
    private final List<Event> events = new CopyOnWriteArrayList<>();
    private PlanOperations plans;
    private Ref person;
    private Ref script;
    private StepSpec author;
    private StepSpec revise;

    @BeforeEach void setup() {
        writes = new WriteCoordinator(db, () -> Optional.of(session), new EventBus() {
            public Subscription subscribe(Optional<Session> s, Set<Topic> topics, Consumer<Event> consumer) {
                throw new UnsupportedOperationException();
            }
            public void publish(Event event) { if (event.topic() == Topic.STEP_CHANGED) events.add(event); }
        });
        plans = new PlanOperations(writes);
        assets = new AssetOperations(writes);
        person = root(success(assets.save(submit(), text(Kind.CHARACTER, null, "林遥", "旧袖章"))));
        script = root(success(assets.save(submit(), text(Kind.SCRIPT, null, "出发", "旧稿", link(person)))));
        author = manual(person);
        revise = manual(script, new Requirement(null, author.id()));
    }

    private static StepSpec manual(Ref base, Requirement... inputs) {
        return new StepSpec(randomUUID(), base, Work.MANUAL, List.of(), List.of(inputs));
    }
    private static Link link(Ref target) { return new Link(target, Use.CHARACTER, "人物", null, null, null); }
    private Write request(StepSpec spec, boolean mark) {
        return new Write(session, new OperationId(randomUUID()), null, mark ? new DraftMark(local(), 1) : null, spec.id());
    }
    private static Feedback report(Plan plan, StepSpec step, Fact fact) {
        return new Feedback(plan.id(), step.id(), plan.revision(), fact, null, null, null, null);
    }
    private Plan get(UUID id) { return success(plans.get(query(), id)); }
    private Plan make(StepSpec... selection) {
        var preview = success(plans.preview(query(), List.of(selection)));
        return get(success(plans.create(plain(), preview)).objects().getFirst());
    }
    private Plan report(UUID id, StepSpec spec, Fact fact) {
        success(plans.feedback(request(spec, false), report(get(id), spec, fact)));
        return get(id);
    }
    private static List<StepState> states(Plan plan) { return plan.ordered().stream().map(Step::state).toList(); }
    private Summary summary(Ref ref) { return success(assets.summary(query(), ref.asset())); }
    private AssetEdit update() { return text(Kind.CHARACTER, person, "林遥", "新袖章"); }

    @Test void previewOnlyOrdersAndCreateChecksProofRangeThenReplaysAcrossSessions() {
        var preview = success(plans.preview(query(), List.of(revise, author)));
        assertEquals(List.of(author, revise), preview.selected());
        assertTrue(success(plans.list(first())).items().isEmpty());
        var changed = new PlanDraft(List.of(author), preview.revision());
        problem(Code.STALE_QUERY, plans.create(plain(), changed));
        var write = plain();
        var accepted = success(plans.create(write, preview));
        UUID id = accepted.objects().getFirst();
        assertEquals(List.of(READY, WAITING), states(get(id)));
        assertEquals(accepted.recorded(), success(plans.created(query(), id)));
        assertEquals(2, events.size());
        assertEquals(accepted, success(plans.create(write, preview)));
        problem(Code.OPERATION_MISMATCH, plans.create(write, changed));
        problem(Code.STATE_CONFLICT, plans.create(plain(), preview));
        problem(Code.STATE_CONFLICT, plans.preview(query(), List.of(author)));
        var old = query();
        reopen();
        plans = new PlanOperations(writes);
        problem(Code.SESSION_INVALID, plans.get(old, id));
        problem(Code.SESSION_INVALID, plans.create(write, preview));
        assertEquals(accepted, success(plans.create(new Write(session, write.id(), null, null, null), preview)));
        assertEquals(List.of(get(id)), success(plans.list(first())).items());
        assertEquals(2, events.size());
    }

    @Test void rejectIncompleteOrWrongInputsReusedTargetsAndWrongWork() {
        problem(Code.INVALID_ARGUMENT, plans.preview(query(), List.of(revise)));
        problem(Code.INVALID_ARGUMENT, plans.preview(query(), List.of(author, manual(person))));
        problem(Code.INVALID_ARGUMENT, plans.preview(query(), List.of(manual(script))));
        problem(Code.INVALID_ARGUMENT, plans.preview(query(), List.of(manual(script, new Requirement(script, null)))));
        problem(Code.INVALID_ARGUMENT, plans.preview(query(), List.of(
                new StepSpec(randomUUID(), person, Work.GENERATE, List.of(), List.of()))));
        problem(Code.INVALID_ARGUMENT, plans.preview(query(), List.of(
                new StepSpec(randomUUID(), person, Work.REPLACE, List.of(), List.of()))));
        problem(Code.INVALID_ARGUMENT, plans.preview(query(), List.of(
                new StepSpec(randomUUID(), person, Work.MANUAL, List.of(randomUUID()), List.of()))));
        var missing = new Ref(script.asset(), new VersionId(randomUUID()));
        problem(Code.VERSION_MISSING, plans.preview(query(), List.of(manual(missing))));
        var cycle = new StepSpec(author.id(), person, Work.MANUAL, List.of(), List.of(new Requirement(null, revise.id())));
        var loop = problem(Code.WAIT_CYCLE, plans.preview(query(), List.of(revise, cycle)));
        assertEquals(3, loop.waiting().size());
        assertTrue(success(plans.list(first())).items().isEmpty());
    }

    @Test void stalePreviewIssueDecisionAndExplicitOldVersionAreDistinct() {
        var stale = success(plans.preview(query(), List.of(author)));
        var current = root(success(assets.save(submit(), update())));
        problem(Code.STALE_QUERY, plans.create(plain(), stale));
        problem(Code.VERSION_CONFLICT, plans.preview(query(), List.of(author)));
        var issue = success(assets.impacts(first(), script)).items().getFirst().causes().getFirst();
        var keepOld = new StepSpec(randomUUID(), script, Work.MANUAL, List.of(issue.id()),
                List.of(new Requirement(person, null)));
        var plan = make(keepOld);
        assertEquals(List.of(keepOld), get(plan.id()).ordered().stream().map(Step::spec).toList());
        success(assets.review(plain(), new Decision(issue.id(), issue.revision(), script, person, current,
                Choice.KEEP, "继续沿用旧版")));
        assertEquals(List.of(BLOCKED), states(get(plan.id())));
        problem(Code.STATE_CONFLICT, plans.feedback(request(keepOld, false), report(plan, keepOld, Fact.STARTED)));
        assertEquals(1, success(plans.list(first())).items().size());
    }

    @Test void aFormalResultAndOnlyThatResultUnlocksNextStepAtomically() {
        var plan = make(revise, author);
        var id = plan.id();
        problem(Code.STATE_CONFLICT, plans.feedback(request(revise, false), report(plan, revise, Fact.STARTED)));
        var start = report(plan, author, Fact.STARTED);
        var key = request(author, false);
        var started = success(plans.feedback(key, start));
        assertEquals(started, success(plans.feedback(key, start)));
        assertEquals(1, get(id).revision());
        problem(Code.STATE_CONFLICT, plans.feedback(request(author, false), start));
        report(id, author, Fact.PROGRESS);
        var awaiting = report(id, author, Fact.READY_TO_ACCEPT);
        assertEquals(List.of(AWAITING_ACCEPTANCE, WAITING), states(awaiting));
        problem(Code.STATE_CONFLICT, plans.feedback(plain(), new Feedback(id, author.id(), awaiting.revision(),
                Fact.SAVED, null, null, started.key(), null)));
        var noChange = text(Kind.CHARACTER, person, "林遥", "旧袖章");
        assertFalse(success(assets.save(request(author, true), noChange)).changed());
        assertEquals(awaiting, get(id));
        var write = request(author, true);
        var result = success(assets.save(write, update()));
        assertEquals(result, success(assets.save(write, update())));
        var done = get(id);
        assertEquals(List.of(DONE, READY), states(done));
        assertEquals(awaiting.revision() + 1, done.revision());
        assertEquals(root(result), done.ordered().getFirst().result());
        assertEquals(1, events.stream().filter(e -> root(result).equals(e.version())).count());
        var confirmation = new Feedback(id, author.id(), done.revision(), Fact.SAVED, null, null, result.key(), null);
        assertFalse(success(plans.feedback(request(author, false), confirmation)).changed());
        assertEquals(done, get(id));
        assertEquals(2, summary(person).versionCount());
        report(id, revise, Fact.STARTED);
        var wrong = text(Kind.SCRIPT, script, "出发", "错误输入", link(person));
        problem(Code.STATE_CONFLICT, assets.save(request(revise, true), wrong));
        var otherPosition = new Link(root(result), Use.CHARACTER, "配角", null, null, null);
        problem(Code.STATE_CONFLICT, assets.save(request(revise, true),
                text(Kind.SCRIPT, script, "出发", "错误位置", otherPosition)));
        assertEquals(1, summary(script).versionCount());
        assertEquals(List.of(DONE, RUNNING), states(get(id)));
        var updated = text(Kind.SCRIPT, script, "出发", "新稿", link(root(result)));
        var saved = success(assets.save(request(revise, true), updated));
        assertEquals(List.of(DONE, DONE), states(get(id)));
        reopen();
        assertEquals(root(saved), get(id).ordered().getLast().result());
        assertEquals(result, success(assets.receipt(query(), result.key())).outcome().value());
        assertEquals(2, summary(script).versionCount());
        assertEquals(2, summary(person).versionCount());
    }

    @Test void aReplacementOfTheSelectedCauseByTheExpectedPredecessorIsNotAnUnrelatedChange() {
        var second = root(success(assets.save(submit(), update())));
        var old = success(assets.impacts(first(), script)).items().getFirst().causes().getFirst();
        var updateAgain = manual(second);
        var dependent = new StepSpec(randomUUID(), script, Work.MANUAL, List.of(old.id()),
                List.of(new Requirement(null, updateAgain.id())));
        var id = make(dependent, updateAgain).id();
        report(id, updateAgain, Fact.STARTED);
        var third = root(success(assets.save(request(updateAgain, true),
                text(Kind.CHARACTER, second, "林遥", "菱形袖章"))));
        assertEquals(List.of(DONE, READY), states(get(id)));
        report(id, dependent, Fact.STARTED);
        success(assets.save(request(dependent, true), text(Kind.SCRIPT, script, "出发", "终稿", link(third))));
        assertEquals(List.of(DONE, DONE), states(get(id)));
    }

    @Test void failedStepOnlyBlocksItsSuccessorsAndDoesNotRedoIndependentWork() {
        var prop = root(success(assets.save(submit(), text(Kind.PROP, null, "邮袋", "红"))));
        var other = manual(prop);
        var id = make(revise, other, author).id();
        report(id, author, Fact.STARTED);
        var failed = report(id, author, Fact.FAILED);
        assertEquals(List.of(READY, BLOCKED, BLOCKED), states(failed));
        assertTrue(failed.ordered().getLast().message().contains(author.id().toString()));
        report(id, other, Fact.STARTED);
        var saved = success(assets.save(request(other, true), text(Kind.PROP, prop, "邮袋", "蓝")));
        reopen();
        assertEquals(List.of(DONE, BLOCKED, BLOCKED), states(get(id)));
        assertEquals(List.of(DONE, RUNNING, WAITING), states(report(id, author, Fact.STARTED)));
        report(id, author, Fact.READY_TO_ACCEPT);
        report(id, author, Fact.FAILED);
        problem(Code.STATE_CONFLICT, plans.feedback(plain(), report(get(id), author, Fact.STARTED)));
        assertEquals(List.of(DONE, AWAITING_ACCEPTANCE, WAITING), states(report(id, author, Fact.READY_TO_ACCEPT)));
        success(assets.save(request(author, true), update()));
        var after = get(id);
        assertEquals(List.of(DONE, DONE, READY), states(after));
        assertEquals(root(saved), after.ordered().getFirst().result());
        problem(Code.STATE_CONFLICT, plans.feedback(plain(), report(after, other, Fact.STARTED)));
        assertEquals(2, summary(prop).versionCount());
    }

    @Test void unrelatedSuccessOrWrongStepCannotCompleteTheSelectedStep() {
        var id = make(author, revise).id();
        report(id, author, Fact.STARTED);
        problem(Code.STATE_CONFLICT, assets.save(request(author, true),
                text(Kind.SCRIPT, script, "出发", "甲", link(person))));
        assertEquals(1, summary(script).versionCount());
        success(assets.save(submit(), update()));
        var blocked = get(id);
        assertEquals(List.of(BLOCKED, BLOCKED), states(blocked));
        assertNull(blocked.ordered().getFirst().result());
        assertEquals(2, summary(person).versionCount());
        reopen();
        assertEquals(blocked, get(id));
    }

    @Test void pendingOperationProtectsStepAndLateFeedbackDoesNotMutateIt() {
        var plan = make(author, revise);
        var pending = new OpKey(project, Action.SAVE_ASSET, new OperationId(randomUUID()));
        await(db.write(project.value(), session.id().value(), () -> OperationRepository.accept(pending,
                "digest", "unrecognized", null, person.asset(), author.id()), seq -> true));
        assertEquals(List.of(BLOCKED, BLOCKED), states(get(plan.id())));
        problem(Code.STATE_CONFLICT, plans.feedback(plain(), report(plan, author, Fact.STARTED)));
        reopen();
        assertEquals(Status.UNKNOWN, success(assets.receipt(query(), pending)).outcome().status());
        assertEquals(List.of(BLOCKED, BLOCKED), states(get(plan.id())));
    }

    @Test void interruptedLocalWriteRequiresCheckingTheOriginalAndExplicitAcceptance() {
        var id = make(author, revise).id();
        report(id, author, Fact.STARTED);
        var pending = new OpKey(project, Action.SAVE_ASSET, new OperationId(randomUUID()));
        await(db.write(project.value(), session.id().value(), () -> OperationRepository.accept(pending,
                "digest", "text-v1:frozen", null, person.asset(), author.id()), seq -> true));
        reopen();
        var receipt = success(assets.receipt(query(), pending)).outcome();
        assertEquals(Status.FAILED, receipt.status());
        assertEquals(Code.PERSISTENCE_ERROR, receipt.problem().code());
        assertEquals(List.of(BLOCKED, BLOCKED), states(get(id)));
        assertEquals(1, summary(person).versionCount());
        problem(Code.STATE_CONFLICT, plans.feedback(plain(), report(get(id), author, Fact.STARTED)));
        report(id, author, Fact.READY_TO_ACCEPT);
        success(assets.save(request(author, true), update()));
        assertEquals(List.of(DONE, READY), states(get(id)));
    }

    @Test void p1OnlyAnInjectedConfirmationCanAdvanceToTheNextAttemptOfTheSameTask() throws Exception {
        var source = root(success(structures.saveShots(submit(),
                new ShotOrder(0, List.of(shot("退潮", script)), List.of(), null))));
        var file = directory.resolve("手工.png");
        assertTrue(ImageIO.write(new BufferedImage(5, 4, BufferedImage.TYPE_INT_RGB), "png", file.toFile()));
        EventBus bus = new EventBus() {
            public Subscription subscribe(Optional<Session> s, Set<Topic> topics, Consumer<Event> consumer) {
                throw new UnsupportedOperationException();
            }
            public void publish(Event event) {}
        };
        var info = new ProjectInfo(project, "邮局", null, directory, true, true);
        try (var resources = new ResourceOperations(db, () -> Optional.of(new Context(session, info)), bus)) {
            var image = success(resources.prepare(session, file));
            var asset = new AssetOperations(new WriteCoordinator(db, () -> Optional.of(session), bus, resources), resources);
            var frame = root(success(asset.importImage(plain(), new ImportImage(randomUUID(), Kind.FRAME,
                    image.image().id(), image.preparation(), "退潮", null, null, true))));
            success(asset.correct(plain(), frame, 0, List.of(new Link(source, Use.SOURCE, "原分镜",
                    null, null, null)), "登记原稿"));
            var draw = new StepSpec(randomUUID(), frame, Work.GENERATE, List.of(),
                    List.of(new Requirement(source, null)));
            UUID id = make(draw).id();
            var task = new TaskId(randomUUID());
            success(plans.feedback(plain(), new Feedback(id, draw.id(), 0, Fact.STARTED, task, 1, null, null)));
            problem(Code.STATE_CONFLICT, plans.feedback(plain(),
                    new Feedback(id, draw.id(), 1, Fact.READY_TO_ACCEPT, task, 1, null, null)));
            success(plans.feedback(plain(), new Feedback(id, draw.id(), 1, Fact.FAILED, task, 1, null, null)));
            var next = new Feedback(id, draw.id(), 2, Fact.STARTED, task, 2, null, null);
            problem(Code.STATE_CONFLICT, plans.feedback(plain(), next));
            var confirmation = request(draw, false);
            var reviewed = new PlanOperations(writes, (key, fact) -> confirmation.equals(key) && next.equals(fact));
            problem(Code.STATE_CONFLICT, reviewed.feedback(plain(), next));
            var approved = success(reviewed.feedback(confirmation, next));
            assertEquals(approved, success(reviewed.feedback(confirmation, next)));
            var active = get(id).ordered().getFirst();
            assertEquals(2, active.attempt());
            assertEquals(task, active.task());
            assertEquals(RUNNING, active.state());
            problem(Code.STATE_CONFLICT, reviewed.feedback(plain(),
                    new Feedback(id, draw.id(), 3, Fact.FAILED, task, 1, null, null)));
            assertEquals(active, get(id).ordered().getFirst());
            resources.detach(session);
        }
    }

    @Test void sqliteThousandStepPreviewCommitAndReadKeepTheExactSelection() {
        var members = new ArrayList<ShotMember>();
        for (int i = 0; i < 1000; i++) members.add(shot("分镜 " + i, script));
        var order = success(structures.saveShots(submit(), new ShotOrder(0, members, List.of(), null)));
        var selection = order.versions().stream().map(b -> manual(b.saved(), new Requirement(script, null))).toList();
        long before = System.nanoTime();
        var draft = success(plans.preview(query(), selection));
        long previewed = System.nanoTime();
        var receipt = success(plans.create(plain(), draft));
        long committed = System.nanoTime();
        var plan = get(receipt.objects().getFirst());
        long loaded = System.nanoTime();
        assertEquals(1000, plan.ordered().size());
        assertEquals(selection, plan.ordered().stream().map(Step::spec).toList());
        assertEquals(1000, events.size());
        System.out.printf(Locale.ROOT, "Plan SQL 1000 steps, preview %.3f ms, create %.3f ms, get %.3f ms%n",
                (previewed - before) / 1e6, (committed - previewed) / 1e6, (loaded - committed) / 1e6);
    }

    @Test void paginationFollowsCreationCommitOrderAndRejectsStalePages() {
        var old = make(author);
        var recent = make(manual(script, new Requirement(person, null)));
        var head = success(plans.list(new Window(query(), 0, 1, null)));
        assertEquals(List.of(recent), head.items());
        assertEquals(1, head.nextOffset());
        var next = new Window(query(), 1, 1, head.revision());
        assertEquals(List.of(old), success(plans.list(next)).items());
        report(old.id(), author, Fact.STARTED);
        problem(Code.STALE_QUERY, plans.list(next));
        assertEquals(List.of(recent, get(old.id())), success(plans.list(first())).items());
    }

    @Test void admissionRejectsAnIncompletePlanEvenWhenItsReferencesStillPassForeignKeys() {
        var initial = make(author, revise);
        boolean rejected = await(db.write(project.value(), session.id().value(), () -> {
            assertEquals(1, sql().update("DELETE FROM step_input WHERE step_id=?", revise.id().toString()));
            assertThrows(IllegalStateException.class, PlanSchema::verify);
            return true;
        }, ignored -> false));
        assertTrue(rejected);
        reopen();
        assertEquals(initial, get(initial.id()));
    }
}
