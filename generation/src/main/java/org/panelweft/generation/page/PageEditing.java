package org.panelweft.generation.page;

import java.util.Objects;

import org.panelweft.api.Detail;
import org.panelweft.api.Layout;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;

/** Immutable form and original formal page. Only the draft sequence is shared between edits. */
public record PageEditing(Session session, Ref base, Long orderRevision, Long linkRevision,
                          Position reductionChoice, String name, PageLayout layout,
                          PageDraftCoordinator drafts, Detail original, String sourceNote, String changeNote) {
    public PageEditing {
        Objects.requireNonNull(session);
        Objects.requireNonNull(name);
        Objects.requireNonNull(layout);
        Objects.requireNonNull(drafts);
        if ((base == null) != (orderRevision != null) || (base == null) != (linkRevision == null)
                || original != null && (!original.info().ref().equals(base)
                || !(original.content() instanceof PageLayout))) {
            throw new IllegalArgumentException("invalid page editing basis");
        }
        if (layout.layout() != Layout.SINGLE || reductionChoice == Position.FULL) reductionChoice = null;
    }

    public PageEditing(Session session, Ref base, Long orderRevision, Long linkRevision,
                       Position reductionChoice, String name, PageLayout layout, PageDraftCoordinator drafts) {
        this(session, base, orderRevision, linkRevision, reductionChoice, name, layout, drafts, null, null, null);
    }

    // The user can confirm a reduction while a two-panel save is still in flight.
    // Preserve that choice locally, but serialize it only against the matching saved layout.
    public Position keepFrom() {
        var before = formalLayout();
        if (before == null || before.layout() != Layout.STACKED || reductionChoice == null) return null;
        return before.slots().stream().anyMatch(slot -> slot.position() == reductionChoice
                && slot.frame().equals(layout.slots().getFirst().frame())) ? reductionChoice : null;
    }

    public boolean readOnly() {
        return drafts.readOnly();
    }

    public PageLayout formalLayout() {
        return original == null ? null : (PageLayout) original.content();
    }

    /** Check retained artwork before the ordinary save command. Core remains authoritative. */
    public boolean preservesArtwork() {
        if (base == null) return true;
        var before = formalLayout();
        if (before == null) return false;
        if (before.layout() == layout.layout()) return before.equals(layout);
        if (before.layout() == Layout.SINGLE) {
            var retained = before.slots().getFirst().frame();
            return layout.slots().stream().anyMatch(s -> retained.equals(s.frame()));
        }
        return keepFrom() != null;
    }

    public PageEditing withName(String nextName) {
        if (readOnly()) throw new IllegalStateException("指定版本只读");
        return new PageEditing(session, base, orderRevision, linkRevision, reductionChoice,
                nextName, layout, drafts, original, sourceNote, changeNote);
    }

    public PageEditing withLayout(PageLayout nextLayout, Position nextKeepFrom) {
        if (readOnly()) throw new IllegalStateException("指定版本只读");
        return new PageEditing(session, base, orderRevision, linkRevision, nextKeepFrom, name,
                nextLayout, drafts, original, sourceNote, changeNote);
    }

    PageEditing withOrderRevision(long revision) {
        return new PageEditing(session, base, revision, linkRevision, reductionChoice,
                name, layout, drafts, original, sourceNote, changeNote);
    }

    PageEditing withContentFrom(PageEditing latest) {
        if (!session.equals(latest.session()) || drafts != latest.drafts()) {
            throw new IllegalArgumentException("编辑内容不属于当前页稿");
        }
        var merged = withName(latest.name()).withLayout(latest.layout(), latest.reductionChoice());
        if (base != null && !base.equals(latest.base()) && merged.keepFrom() == null) {
            return merged.withLayout(merged.layout(), null);
        }
        return merged;
    }
}
