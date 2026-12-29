package org.panelweft.generation.page;

import java.util.Objects;

import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;

/**
 * In-memory page editing form. The formal page, its order and its draft are Core-owned; this
 * record only freezes what the user is currently editing and the stable draft session.
 */
public record PageEditing(
        Session session,
        Ref base,
        Long orderRevision,
        Long linkRevision,
        Position keepFrom,
        String name,
        PageLayout layout,
        PageDraftCoordinator drafts) {

    public PageEditing {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(drafts, "drafts");
        if ((base == null) != (orderRevision != null) || (base == null) != (linkRevision == null)) {
            throw new IllegalArgumentException("invalid page editing basis");
        }
    }

    public PageEditing withName(String nextName) {
        return new PageEditing(session, base, orderRevision, linkRevision, keepFrom,
                Objects.requireNonNull(nextName, "nextName"), layout, drafts);
    }

    public PageEditing withLayout(PageLayout nextLayout, Position nextKeepFrom) {
        return new PageEditing(session, base, orderRevision, linkRevision, nextKeepFrom, name,
                Objects.requireNonNull(nextLayout, "nextLayout"), drafts);
    }
}
