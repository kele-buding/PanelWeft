package org.panelweft.generation.page;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;

/**
 * Bounded undo/redo snapshots for the page form. A snapshot restores only editable content; the
 * current formal basis and the shared draft coordinator always come from the current form, so an
 * undo after a successful save cannot resurrect an old page base.
 */
public final class PageEditHistory {
    private static final int LIMIT = 100;
    private final Deque<PageEditing> undo = new ArrayDeque<>();
    private final Deque<PageEditing> redo = new ArrayDeque<>();

    /** Call before replacing the current form with a new user edit. */
    public void remember(PageEditing beforeEdit) {
        Objects.requireNonNull(beforeEdit, "beforeEdit");
        undo.addLast(beforeEdit);
        while (undo.size() > LIMIT) undo.removeFirst();
        redo.clear();
    }

    public Optional<PageEditing> undo(PageEditing current) {
        Objects.requireNonNull(current, "current");
        if (undo.isEmpty()) return Optional.empty();
        redo.addLast(current);
        return Optional.of(rebind(undo.removeLast(), current));
    }

    public Optional<PageEditing> redo(PageEditing current) {
        Objects.requireNonNull(current, "current");
        if (redo.isEmpty()) return Optional.empty();
        undo.addLast(current);
        return Optional.of(rebind(redo.removeLast(), current));
    }

    public void clear() {
        undo.clear();
        redo.clear();
    }

    public boolean canUndo() {
        return !undo.isEmpty();
    }

    public boolean canRedo() {
        return !redo.isEmpty();
    }

    public int undoDepth() {
        return undo.size();
    }

    private static PageEditing rebind(PageEditing content, PageEditing basis) {
        if (!content.session().equals(basis.session())
                || content.drafts() != basis.drafts()) {
            throw new IllegalArgumentException("history snapshot belongs to another page form");
        }
        return new PageEditing(basis.session(), basis.base(), basis.orderRevision(),
                basis.linkRevision(), content.keepFrom(), content.name(), content.layout(),
                basis.drafts());
    }
}
