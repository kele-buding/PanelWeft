package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;

import static org.panelweft.core.DraftCodec.base;
import static org.panelweft.core.DraftCodec.kind;

/** Use only identities from the submitted editor and its own receipt. Independent pointer changes never rebase input. */
record DraftHandoff(DraftId id, Edit submitted, Receipt receipt) {
    static boolean sameEditor(Edit first, Edit second) {
        if (first.getClass() != second.getClass() || kind(first) != kind(second)) return false;
        Ref a = base(first);
        Ref b = base(second);
        return a == null ? b == null : b != null && a.asset().equals(b.asset());
    }

    static boolean sameBasis(Edit first, Edit second) {
        if (!sameEditor(first, second) || !Objects.equals(base(first), base(second))) return false;
        return switch (first) {
            case AssetEdit a -> Objects.equals(a.baseLinkRevision(), ((AssetEdit) second).baseLinkRevision());
            case NovelEdit n -> sameBook(n, (NovelEdit) second);
            case ShotOrder s -> sameShots(s, (ShotOrder) second);
            case PageOrder p -> p.revision() == ((PageOrder) second).revision();
            case PageEdit p -> Objects.equals(p.orderRevision(), ((PageEdit) second).orderRevision())
                    && Objects.equals(p.linkRevision(), ((PageEdit) second).linkRevision());
            case Swap s -> s.linkRevision() == ((Swap) second).linkRevision();
        };
    }

    private static boolean sameBook(NovelEdit before, NovelEdit after) {
        if (!Objects.equals(before.source(), after.source())) return false;
        Map<DraftId, Ref> initial = new HashMap<>();
        for (var c : before.chapters()) initial.put(c.local(), c.base());
        return after.chapters().stream().allMatch(c -> !initial.containsKey(c.local())
                || Objects.equals(c.base(), initial.get(c.local())));
    }

    private static boolean sameShots(ShotOrder before, ShotOrder after) {
        if (before.revision() != after.revision()) return false;
        Map<DraftId, Ref> initial = new HashMap<>();
        for (var m : before.members()) initial.put(m.local(), m.base());
        return after.members().stream().allMatch(m -> !initial.containsKey(m.local())
                || Objects.equals(m.base(), initial.get(m.local())));
    }

    Ref bound() {
        for (var binding : receipt.versions()) if (id.equals(binding.local())) return binding.saved();
        return null;
    }

    Edit rebase(Edit later) {
        if (!sameBasis(submitted, later)) throw new IllegalStateException("Draft basis changed");
        var bindings = new HashMap<DraftId, Ref>();
        for (var b : receipt.versions()) bindings.put(b.local(), b.saved());
        Ref saved = bindings.get(id);
        return switch (later) {
            case AssetEdit a -> asset(a, saved);
            case NovelEdit n -> book(n, bindings);
            case ShotOrder shots -> shots(shots, bindings);
            case PageOrder pages -> new PageOrder(receipt.structureRevision(), pages.members());
            case PageEdit p -> {
                PageLayout applied = ((PageEdit) submitted).layout();
                yield new PageEdit(saved, p.name(), p.layout(), null,
                        applied.layout() == p.layout().layout() ? null : p.keepFrom(),
                        saved.equals(p.base()) ? p.linkRevision() : 0L, p.sourceNote(), p.changeNote());
            }
            case Swap swap -> {
                var applied = new EnumMap<Position, Ref>(Position.class);
                for (var change : ((Swap) submitted).selected()) applied.put(change.position(), change.replacement());
                var changes = swap.selected().stream().map(c -> new SlotChange(c.position(),
                        applied.getOrDefault(c.position(), c.original()), c.replacement())).toList();
                yield new Swap(saved, saved.equals(swap.page()) ? swap.linkRevision() : 0L, changes,
                        swap.otherDecisions(), swap.sourceNote(), swap.changeNote());
            }
        };
    }

    private static AssetEdit asset(AssetEdit edit, Ref saved) {
        if (edit == null || saved == null || saved.equals(edit.base())) return edit;
        return new AssetEdit(edit.kind(), saved, 0L, edit.name(), edit.content(), edit.inputs(),
                edit.preparation(), edit.sourceNote(), edit.changeNote());
    }

    private NovelEdit book(NovelEdit later, Map<DraftId, Ref> bindings) {
        var chapters = new ArrayList<ChapterEdit>();
        var removed = new HashSet<AssetId>();
        for (var old : ((NovelEdit) submitted).chapters()) {
            removed.add(bindings.getOrDefault(old.local(), old.base()).asset());
        }
        for (var item : later.chapters()) {
            var resolved = bindings.getOrDefault(item.local(), item.base());
            if (resolved != null) removed.remove(resolved.asset());
            chapters.add(new ChapterEdit(item.local(), resolved, item.title(), item.body(), null));
        }
        return new NovelEdit(bindings.get(id), later.name(), null, chapters, removed,
                later.sourceNote(), later.changeNote());
    }

    private ShotOrder shots(ShotOrder later, Map<DraftId, Ref> bindings) {
        var members = new ArrayList<ShotMember>();
        var missing = new LinkedHashSet<AssetId>();
        for (var old : ((ShotOrder) submitted).members()) {
            missing.add(bindings.getOrDefault(old.local(), old.base()).asset());
        }
        for (var item : later.members()) {
            var resolved = bindings.getOrDefault(item.local(), item.base());
            if (resolved != null) missing.remove(resolved.asset());
            members.add(new ShotMember(item.local(), resolved, resolved == null ? item.copiedFrom() : null,
                    asset(item.edit(), resolved)));
        }
        var removed = new ArrayList<Removal>();
        for (var removal : later.removed()) if (missing.remove(removal.asset())) removed.add(removal);
        // A previously local member has no confirmed usage yet. Revision zero forces a fresh lookup.
        for (var absent : missing) removed.add(new Removal(absent, 0));
        return new ShotOrder(receipt.structureRevision(), members, removed, later.filterScript());
    }
}
