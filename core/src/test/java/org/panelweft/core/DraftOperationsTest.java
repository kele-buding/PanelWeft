package org.panelweft.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.persistence.ProjectTransactions;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class DraftOperationsTest extends StructureFixture {
    private final DraftId id = local();
    private final DraftMark eight = new DraftMark(id, 8);
    private final DraftMark nine = new DraftMark(id, 9);

    private Draft recovered() {
        return success(drafts.read(query(), id)).orElseThrow();
    }

    private AssetEdit character(String body) {
        return text(Kind.CHARACTER, null, "小满", body);
    }

    @Test void successAdvancesOnlySubmittedSequenceAndNeverOverwritesTheNextEdit() {
        var edit = character("蓝围巾");
        var next = character("白围巾");
        var head = success(drafts.put(session, eight, edit));
        assertEquals(head, success(drafts.put(session, eight, edit)));
        problem(Code.STATE_CONFLICT, drafts.put(session, eight, next));
        var other = new DraftMark(local(), 8);
        success(drafts.put(session, other, edit));
        success(drafts.put(session, nine, next));
        var window = success(drafts.list(new Window(query(), 0, 1, null), null));
        assertEquals(1, window.nextOffset());
        assertTrue(success(writes.pending(session)).isEmpty());

        var request = submit(eight);
        var saved = success(assets.save(request, edit));
        var first = root(saved);
        assertEquals(edit.content(), success(assets.detail(query(), first)).content());
        assertEquals(saved, success(assets.save(request, edit)));
        assertEquals(edit, success(drafts.read(query(), other.draft())).orElseThrow().edit());
        problem(Code.STALE_QUERY, drafts.list(new Window(query(), 1, 1, window.revision()), null));
        var old = session;
        reopen();
        problem(Code.SESSION_INVALID, drafts.put(old, nine, next));
        problem(Code.STATE_CONFLICT, drafts.put(session, eight, edit));
        assertEquals(9, recovered().head().sequence());
        assertEquals(first, recovered().head().base());
        assertEquals(List.of(recovered().head()), success(drafts.list(first(), first.asset())).items());
        var rebased = (AssetEdit) recovered().edit();
        assertEquals(next.content(), rebased.content());
        var second = success(assets.save(submit(nine), rebased)).versions().getFirst();
        assertEquals(first.asset(), second.saved().asset());
        assertEquals(2, second.versionNumber());
        assertTrue(success(drafts.read(query(), id)).isEmpty());
        assertEquals(1, success(drafts.list(first(), null)).items().size());
    }

    @Test void onlyOverlappingRequestsMayUseTheEarlierSavesBinding() {
        var original = character("蓝");
        var newer = character("白");
        var held = new DelayedFirstWrite();
        services(held);
        var queued = drafts.put(session, nine, newer);
        assertFalse(writes.pauseIfIdle());
        var saved = root(success(assets.save(submit(eight), original)));
        held.release();
        assertEquals(saved, success(queued).base());
        assertEquals(newer.content(), ((AssetEdit) recovered().edit()).content());
        problem(Code.STATE_CONFLICT, drafts.put(session, new DraftMark(id, 10), newer));
        assertEquals(saved, recovered().head().base());
    }

    @Test void delayedAutosaveCannotResurrectADiscardedOrSupersededDraft() {
        var pending = new DelayedFirstWrite();
        services(pending);
        var late = drafts.put(session, eight, character("初稿"));
        success(drafts.put(session, nine, character("次稿")));
        success(drafts.discard(session, eight));
        success(drafts.discard(session, eight));
        pending.release();
        problem(Code.STATE_CONFLICT, late);
        assertEquals(character("次稿"), recovered().edit());
        success(drafts.discard(session, nine));
        reopen();
        problem(Code.STATE_CONFLICT, drafts.put(session, nine, character("次稿")));
        assertTrue(success(drafts.read(query(), id)).isEmpty());
        assertTrue(success(drafts.list(first(), null)).items().isEmpty());
    }

    @Test void interruptedReplacementAndInterruptedHandoffPreserveTheLastSuccessfulInput() {
        var initial = character("初稿");
        var next = character("次稿");
        success(drafts.put(session, eight, initial));
        failAt("draft");
        problem(Code.PERSISTENCE_ERROR, drafts.put(session, nine, next));
        assertEquals(initial, recovered().edit());
        failAt(null);
        success(drafts.put(session, nine, next));
        failAt("draft");
        problem(Code.PERSISTENCE_ERROR, assets.save(submit(eight), initial));
        failAt(null);
        reopen();
        assertEquals(next, recovered().edit());
        assertTrue(success(assets.search(first(), new Filter(null, null, Purpose.MANAGE, false))).items().isEmpty());
        var saved = success(assets.save(submit(eight), initial));
        assertEquals(root(saved), recovered().head().base());
    }

    @Test void unfinishedTextLayoutAndOrderSurviveReopeningWithoutFormalEffects() {
        var pages = new PageOrder(0, List.of());
        var page = new PageEdit(null, "", new PageLayout(Layout.SINGLE,
                List.of(new Slot(Position.FULL, null))), 0L, null, null, null, null);
        var body = text(Kind.SCRIPT, null, "", "");
        var snapshots = List.<Edit>of(pages, page, body, new ShotOrder(0, List.of(), List.of(), null),
                text(Kind.SHOT, null, "", ""), book());
        Map<DraftId, Edit> expected = new HashMap<>();
        for (var edit : snapshots) {
            var mark = new DraftMark(local(), 0);
            expected.put(mark.draft(), edit);
            success(drafts.put(session, mark, edit));
        }
        reopen();
        for (var entry : expected.entrySet()) {
            assertEquals(entry.getValue(), success(drafts.read(query(), entry.getKey())).orElseThrow().edit());
        }
        var foreign = new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()));
        problem(Code.ILLEGAL_REFERENCE, drafts.put(session, eight, text(Kind.CHARACTER, foreign, "", "")));
        assertTrue(success(writes.pending(session)).isEmpty());
        assertEquals(snapshots.size(), success(drafts.list(first(), null)).items().size());
    }

    @Test void firstBookSaveRebindsNewChaptersAndCarriesOmittedOnesAsRemovals() {
        var original = book();
        var top = original.chapters().getFirst();
        var revised = new NovelEdit(null, "改名", original.source(), List.of(
                new ChapterEdit(top.local(), null, "新上", "第二天", top.original())), Set.of(), null, null);
        var held = new DelayedFirstWrite();
        services(held);
        var saving = structures.saveNovel(submit(eight), original);
        await(held.entered);
        success(drafts.put(session, nine, revised));
        held.release();
        var saved = success(saving);
        reopen();
        var restored = (NovelEdit) recovered().edit();
        assertNull(restored.source());
        assertEquals(root(saved), restored.base());
        assertEquals(saved.versions().get(1).saved(), restored.chapters().getFirst().base());
        assertEquals(Set.of(saved.versions().getLast().saved().asset()), restored.removed());
        assertNull(restored.chapters().getFirst().original());
        var next = success(structures.saveNovel(submit(nine), restored));
        assertEquals(List.of(2L, 2L), next.versions().stream().map(Binding::versionNumber).toList());
        assertEquals(1, success(structures.chapters(query(), root(next))).size());
        assertEquals(2, success(structures.chapters(query(), root(saved))).size());
    }

    @Test void shotHandoffBindsByLocalAndRequiresFreshUsageBeforeRemovingANewShot() {
        var a = shot("甲", null);
        var b = shot("乙", null);
        var original = new ShotOrder(0, List.of(a, b), List.of(), null);
        var changed = new ShotMember(b.local(), null, null, text(Kind.SHOT, null, "新乙", "升起"));
        var next = new ShotOrder(0, List.of(changed), List.of(), null);
        success(drafts.put(session, nine, next));
        var saved = success(structures.saveShots(submit(eight), original));
        reopen();
        var pending = (ShotOrder) recovered().edit();
        var member = pending.members().getFirst();
        assertEquals(saved.structureRevision(), pending.revision());
        assertEquals(saved.versions().getLast().saved(), member.base());
        assertEquals(member.base(), member.edit().base());
        assertEquals(changed.edit().content(), member.edit().content());
        assertEquals(root(saved).asset(), pending.removed().getFirst().asset());
        problem(Code.STRUCTURE_CONFLICT, structures.saveShots(submit(nine), pending));
        long usage = success(dependencies.usage(query(), root(saved).asset())).revision();
        var confirmed = new ShotOrder(pending.revision(), pending.members(),
                List.of(new Removal(root(saved).asset(), usage)), null);
        var result = success(structures.saveShots(submit(new DraftMark(id, 10)), confirmed));
        assertEquals(2, result.versions().getFirst().versionNumber());
        assertEquals(List.of(member.base().asset()), success(structures.order(query(), OrderKind.SHOTS)).members());
        assertTrue(success(assets.summary(query(), root(saved).asset())).active());
        reopen();
    }

    private final class DelayedFirstWrite implements ProjectTransactions {
        private final AtomicBoolean first = new AtomicBoolean(true);
        private final CompletableFuture<Void> gate = new CompletableFuture<>();
        private final CompletableFuture<Void> entered = new CompletableFuture<>();

        private void release() { gate.complete(null); }

        public <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work) {
            return db.read(project, session, work);
        }

        public <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work, Predicate<T> commitIf) {
            if (!first.compareAndSet(true, false)) return db.write(project, session, work, commitIf);
            entered.complete(null);
            return gate.thenCompose(ignored -> db.write(project, session, work, commitIf));
        }
    }
}
