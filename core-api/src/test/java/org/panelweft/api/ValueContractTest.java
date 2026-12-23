package org.panelweft.api;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class ValueContractTest {
    private final Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private final Query query = new Query(session, randomUUID());
    private final Ref ref = new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()));
    private final Ability ability = new Ability(true, true, true);

    @Test
    void batchesAndSummariesAreDetachedFromTheirInputs() {
        var causes = new HashSet<>(Set.of(IssueKind.BROKEN));
        var summary = new Summary(ref.asset(), Kind.FRAME, "甲", true, ref, 4, 5,
                Access.AVAILABLE, ability, causes);
        var items = new ArrayList<>(List.of(summary));
        var batch = new Batch<>(query, items, null, 1);
        items.clear();
        causes.clear();
        assertEquals(List.of(summary), batch.items());
        assertEquals(Set.of(IssueKind.BROKEN), summary.problems());
        assertThrows(UnsupportedOperationException.class, batch.items()::clear);
        assertThrows(UnsupportedOperationException.class, summary.problems()::clear);
        items.add(null);
        assertThrows(NullPointerException.class, () -> new Batch<>(query, items, null, 0));
    }

    @Test
    void switchingDoesNotRenumberHistoryOrMergeTheTwoNotes() {
        var old = new Ref(ref.asset(), new VersionId(randomUUID()));
        var info = new VersionInfo(old, 5, ref, 4, true, Origin.IMPORTED, Instant.EPOCH,
                "外部修稿", "调整袖章", null, Access.AVAILABLE, ability);
        assertNotEquals(info.sourceNote(), info.changeNote());
        assertEquals(5, info.versionNumber());
        assertEquals(4, info.currentVersionNumber());
        assertThrows(IllegalArgumentException.class, () -> new Binding(null, ref, 0));
        assertThrows(IllegalArgumentException.class, () -> new Summary(ref.asset(), Kind.FRAME, "甲",
                true, ref, 6, 5, Access.AVAILABLE, ability, Set.of()));
    }

    @Test
    void brokenTraceCanKeepThePointerWhenTheVersionRecordIsMissing() {
        var output = new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()));
        var link = new Link(ref, Use.PANEL, "TOP", null, null, null);
        var edge = new Edge(output, link, null, ref, null, true, Access.MISSING);
        assertEquals(ref, edge.currentInput());
        assertNull(edge.currentNumber());
        assertThrows(IllegalArgumentException.class,
                () -> new Edge(output, link, null, null, 1L, true, Access.MISSING));
    }

    @Test
    void lookupSuccessIsIndependentOfAnUnknownWrite() {
        var key = new OpKey(session.project(), Action.SAVE_ASSET, new OperationId(randomUUID()));
        var problem = new Problem(Code.PENDING, "待核对", null, randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null);
        var lookup = new Lookup(key, new Result<>(Status.UNKNOWN, null, problem));
        var response = new Result<>(Status.OK, lookup, null);
        assertEquals(Status.UNKNOWN, response.value().outcome().status());
        assertThrows(IllegalArgumentException.class, () -> new Result<>(Status.OK, null, null));
        assertThrows(IllegalArgumentException.class, () -> new Result<>(Status.FAILED, null, problem));
        assertThrows(IllegalArgumentException.class, () -> new Result<>(Status.CHECK, lookup, problem));
    }

    @Test
    void initializationCanBeLocatedWithoutASession() {
        var key = new OpKey(session.project(), Action.CREATE_PROJECT, new OperationId(randomUUID()));
        var pending = new PendingOperation(key, null, null, null, null, null, null,
                Path.of("project"), Status.UNKNOWN, Instant.EPOCH);
        assertEquals(key, pending.key());
        assertThrows(IllegalArgumentException.class, () -> new PendingOperation(key, null, null, null,
                null, null, null, null, Status.UNKNOWN, Instant.EPOCH));
    }

    @Test
    void draftCanBeIncompleteButCannotAcquireAHiddenBusinessDefault() {
        var empty = new Slot(Position.FULL, null);
        var page = new PageEdit(null, "", new PageLayout(Layout.SINGLE, List.of(empty)),
                0L, null, null, null, null);
        assertNull(page.layout().slots().getFirst().frame());
        assertNull(page.changeNote());
        assertNull(page.sourceNote());
        assertThrows(IllegalArgumentException.class, () -> new PageRange(1, null));
        assertThrows(IllegalArgumentException.class, () -> new ReadImage(new ResourceId(randomUUID()),
                ReadUse.EXPORT, null, null, null));
    }

    @Test
    void filteredOrderIsAnImmutableFullProposal() {
        var local = new DraftId(randomUUID());
        var member = new ShotMember(local, ref, null, null);
        var order = new ShotOrder(1, List.of(member), List.of(), ref);
        assertEquals(local, order.members().getFirst().local());
        assertThrows(IllegalArgumentException.class, () -> new ShotOrder(1, List.of(),
                List.of(new Removal(ref.asset(), 0)), ref));
    }

    @Test
    void publicDataMustNotPrintOriginalTextOrProviderAddresses() {
        String text = "full-novel-body";
        assertFalse(new TextContent(text, "", "").toString().contains(text));
        assertFalse(new NovelContent(text, List.of()).toString().contains(text));
        assertFalse(new Endpoint(randomUUID(), Mode.REAL, "https://example.invalid", "model")
                .toString().contains("example.invalid"));
    }

    @Test
    void changesAndJobsHaveExplicitIdentity() {
        var key = new OpKey(session.project(), Action.SET_ACTIVE, new OperationId(randomUUID()));
        var event = new Event(randomUUID(), session, Topic.ASSET_STATE_CHANGED, Instant.EPOCH,
                key, ref, null, null, null);
        assertEquals(ref.asset(), event.version().asset());
        assertThrows(NullPointerException.class, () -> new Event(randomUUID(), session,
                Topic.ASSET_STATE_CHANGED, Instant.EPOCH, key, null, null, null, null));
        var progress = new Progress("准备", 0, null);
        assertThrows(IllegalArgumentException.class, () -> new JobView(randomUUID(), session,
                " ", JobState.QUEUED, progress, true, null));
    }
}
