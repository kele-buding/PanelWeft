package org.panelweft.app;

import java.util.ArrayList;
import java.util.List;
import org.panelweft.api.Ref;

/** Exact versions have distinct entries, even when two versions have identical display names. */
final class RecentGraphs {
    static final int LIMIT = 8;
    private final List<Ref> refs = new ArrayList<>();

    void visit(Ref ref) {
        refs.remove(ref);
        refs.addFirst(ref);
        if (refs.size() > LIMIT) refs.removeLast();
    }

    void restore(List<Ref> ordered) {
        refs.clear();
        ordered.reversed().forEach(this::visit);
    }

    List<Ref> snapshot() { return List.copyOf(refs); }
}
