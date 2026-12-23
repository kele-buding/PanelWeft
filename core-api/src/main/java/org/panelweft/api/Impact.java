package org.panelweft.api;

import java.util.List;
import java.util.Objects;

public record Impact(Ref output, List<Issue> causes) {
    public Impact {
        Objects.requireNonNull(output, "output");
        causes = List.copyOf(causes);
    }
}
