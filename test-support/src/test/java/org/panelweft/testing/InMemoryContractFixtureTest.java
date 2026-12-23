package org.panelweft.testing;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class InMemoryContractFixtureTest {
    private final ContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final Query query = new Query(session, randomUUID());
    private final DraftId draft = new DraftId(randomUUID());

    private Write write(long sequence) {
        return new Write(session, new OperationId(randomUUID()), null, new DraftMark(draft, sequence), null);
    }

    private static AssetEdit edit(Ref base, String name, String text) {
        return new AssetEdit(Kind.CHARACTER, base, base == null ? null : 0L, name,
                new TextContent(text, "", ""), List.of(), null, "人物设定", "补充外观");
    }

    private static <T> T read(CompletionStage<Result<T>> response) {
        Result<T> result = response.toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        return result.value();
    }

    @Test
    void isolatedResetAndUnsupportedCallsAreObservable() {
        var before = fixture.inspect(session.project());
        var other = new InMemoryContractFixture(() -> 3);
        Session another = other.reset();
        assertEquals(3, other.inspect(another.project()).calls());
        assertSame(fixture.commands(), fixture.commands());
        read(fixture.commands().save(write(1), edit(null, "司机", "蓝帽子")));
        assertEquals(before.versions(), other.inspect(another.project()).versions());
        assertEquals(Code.SESSION_INVALID, other.queries().search(
                new Window(query, 0, 2, null), new Filter(null, null, Purpose.MANAGE, false))
                .toCompletableFuture().join().problem().code());
        assertThrows(UnsupportedOperationException.class, () -> fixture.plans().list(new Window(query, 0, 2, null)));
        assertThrows(UnsupportedOperationException.class, () -> fixture.next("DraftService.put", Injection.EMPTY));
        assertEquals(before, fixture.inspect(fixture.reset().project()));
    }

    @Test
    void heldReadPreservesItsOwnSnapshotAndStalePaginationFails() {
        Filter filter = new Filter(null, null, Purpose.MANAGE, false);
        Window first = new Window(query, 0, 1, null);
        fixture.next("AssetQueryService.search", Injection.HOLD);
        var held = fixture.queries().search(first, filter);
        assertFalse(held.toCompletableFuture().isDone());
        read(fixture.commands().save(write(1), edit(null, "司机", "蓝帽子")));
        fixture.deliver(query.request());
        var snapshot = read(held);
        assertEquals(1, snapshot.items().size());
        Window next = new Window(query, snapshot.nextOffset(), 1, snapshot.revision());
        assertEquals(Code.STALE_QUERY, fixture.queries().search(next, filter)
                .toCompletableFuture().join().problem().code());
        fixture.next("AssetQueryService.search", Injection.EMPTY);
        fixture.next("AssetQueryService.search", Injection.READ_FAILURE);
        assertTrue(read(fixture.queries().search(first, filter)).items().isEmpty());
        assertEquals(Status.FAILED, fixture.queries().search(first, filter).toCompletableFuture().join().status());
        assertEquals(1, read(fixture.queries().search(first, filter)).items().size());
    }

    @Test
    void versionHistoryRetainsExactIdentityAndReplayDoesNotPublishAgain() {
        Write first = write(1);
        var one = edit(null, "司机", "蓝帽子");
        List<Event> seen = new ArrayList<>();
        Subscription sub = fixture.events().subscribe(Optional.of(session), Set.of(Topic.VERSION_CREATED), seen::add);
        fixture.next("AssetCommandService.save", Injection.HOLD);
        Receipt initial = read(fixture.commands().save(first, one));
        assertTrue(seen.isEmpty());
        fixture.deliver(first.id().value());
        assertEquals(initial.key(), seen.getFirst().cause());
        sub.close();
        Ref base = initial.versions().getFirst().saved();
        var second = edit(base, "司机", "黄帽子");
        Ref current = read(fixture.commands().save(write(2), second)).versions().getFirst().saved();
        assertEquals(initial, read(fixture.commands().save(first, one)));
        assertEquals(Code.OPERATION_MISMATCH, fixture.commands().save(first, second)
                .toCompletableFuture().join().problem().code());
        assertEquals(Status.CHECK, fixture.commands().save(write(3), second)
                .toCompletableFuture().join().status());
        assertEquals(1, seen.size());
        assertEquals(2, fixture.inspect(session.project()).successReceipts());
        assertEquals(current, read(fixture.queries().detail(query, base)).info().current());
        assertEquals(2, read(fixture.queries().summary(query, base.asset())).versionCount());
        var history = read(fixture.queries().versions(new Window(query, 0, 8, null), base.asset(), Purpose.TRACE));
        assertEquals(List.of(2L, 1L), history.items().stream().map(VersionInfo::versionNumber).toList());
        assertEquals("人物设定", history.items().getFirst().sourceNote());
        assertEquals("补充外观", history.items().getFirst().changeNote());
    }

    @Test
    void confirmedDuplicateMustMatchTheOriginalRequest() {
        var duplicate = edit(null, "林遥", "另一名乘客");
        Write first = write(1);
        var result = fixture.commands().save(first, duplicate).toCompletableFuture().join();
        assertEquals(Status.CHECK, result.status());
        assertEquals(Code.DUPLICATE_NAME, result.problem().code());
        var confirmation = new Write(session, new OperationId(randomUUID()), result.problem().evidence(),
                first.submitted(), null);
        read(fixture.commands().save(confirmation, duplicate));
        assertEquals(2, read(fixture.queries().search(new Window(query, 0, 8, null),
                new Filter(Kind.CHARACTER, "林遥", Purpose.MANAGE, false))).items().size());
    }

    @Test
    void trustedReopenEndsInterruptedSaveAndAnUntrustedReopenDoesNot() {
        var first = write(1);
        var one = edit(null, "司机", "白帽子");
        fixture.next("AssetCommandService.save", Injection.CRASH_BEFORE_COMMIT);
        assertEquals(Status.UNKNOWN, fixture.commands().save(first, one).toCompletableFuture().join().status());
        fixture.next("ProjectService.open", Injection.UNTRUSTED);
        var uncertain = fixture.reopen(session.project());
        var pending = read(fixture.projects().pending(Optional.of(uncertain))).getFirst();
        assertEquals(Status.UNKNOWN, pending.status());
        assertEquals(Code.STATE_CONFLICT, fixture.projects().acknowledge(Optional.of(uncertain),
                pending.key(), Status.UNKNOWN).toCompletableFuture().join().problem().code());
        Session trusted = fixture.reopen(session.project());
        assertEquals(Status.FAILED, read(fixture.projects().pending(Optional.of(trusted))).getFirst().status());
        assertEquals(0, fixture.inspect(session.project()).successReceipts());
        var retry = new Write(trusted, new OperationId(randomUUID()), null, first.submitted(), null);
        read(fixture.commands().save(retry, one));
        assertEquals(1, fixture.inspect(session.project()).successReceipts());
    }

    @Test
    void queryFailureAndMissingRecordsNeverTurnSuccessIntoFailure() {
        var saved = read(fixture.commands().save(write(1), edit(null, "司机", "白帽子")));
        fixture.next("AssetCommandService.receipt", Injection.NO_RECORD);
        fixture.next("AssetCommandService.receipt", Injection.READ_FAILURE);
        assertEquals(Status.UNKNOWN, read(fixture.commands().receipt(query, saved.key())).outcome().status());
        assertEquals(Status.FAILED, fixture.commands().receipt(query, saved.key()).toCompletableFuture().join().status());
        assertEquals(saved, read(fixture.commands().receipt(query, saved.key())).outcome().value());
    }

    @Test
    void lateDraftCannotReplaceNewerInputOrReviveDiscardedWork() {
        var eight = write(8);
        var nine = write(9);
        var old = edit(null, "司机", "蓝帽子");
        var newer = edit(null, "司机", "黄帽子");
        fixture.next("DraftService.put", Injection.HOLD);
        var delayed = fixture.drafts().put(session, eight.submitted(), old);
        read(fixture.drafts().put(session, nine.submitted(), newer));
        Ref base = read(fixture.commands().save(eight, old)).versions().getFirst().saved();
        fixture.deliver(draft.value());
        assertEquals(Code.STATE_CONFLICT, delayed.toCompletableFuture().join().problem().code());
        var reopened = fixture.reopen(session.project());
        Query current = new Query(reopened, randomUUID());
        Draft restored = read(fixture.drafts().read(current, draft)).orElseThrow();
        assertEquals(base, restored.head().base());
        assertEquals(newer.content(), ((AssetEdit) restored.edit()).content());
        read(fixture.drafts().discard(reopened, nine.submitted()));
        assertEquals(Code.STATE_CONFLICT, fixture.drafts().put(reopened, nine.submitted(), newer)
                .toCompletableFuture().join().problem().code());
        assertTrue(read(fixture.drafts().read(current, draft)).isEmpty());
    }

    @Test
    void jobLabelsAndCooperativeCancellationStayBoundToTheJobId() {
        CompletableFuture<Result<Unit>> work = new CompletableFuture<>();
        var control = new AtomicReference<JobControl>();
        Job<Unit> first = fixture.tasks().submit(session, "导入", true, handle -> {
            control.set(handle);
            handle.report(new Progress("读取", 1, 2L));
            return work;
        });
        Job<Unit> second = fixture.tasks().submit(session, "导入", false,
                handle -> CompletableFuture.completedFuture(new Result<>(Status.OK, Unit.DONE, null)));
        var cancelling = read(fixture.tasks().cancel(session, first.id()));
        assertEquals("导入", cancelling.label());
        assertEquals("读取", cancelling.progress().stage());
        assertTrue(control.get().cancellationRequested());
        assertEquals(JobState.CANCELLING, cancelling.state());
        work.complete(FixtureState.fail(Code.CANCELLED));
        assertEquals(Code.CANCELLED, first.completion().toCompletableFuture().join().problem().code());
        var jobs = read(fixture.tasks().jobs(query));
        assertEquals(List.of(first.id(), second.id()), jobs.stream().map(JobView::job).toList());
        assertEquals(List.of(JobState.CANCELLED, JobState.COMPLETED), jobs.stream().map(JobView::state).toList());
    }
}
