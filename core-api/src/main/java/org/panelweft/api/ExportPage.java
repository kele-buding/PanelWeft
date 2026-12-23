package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record ExportPage(int number, Ref page, PageLayout layout,
                         List<ResourceId> originals, List<Issue> unresolved) {
    public ExportPage {
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(layout, "layout");
        originals = List.copyOf(originals);
        unresolved = List.copyOf(unresolved);
        if (number <= 0) {
            throw new IllegalArgumentException("invalid number");
        }
    }
}
