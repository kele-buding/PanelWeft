package org.panelweft.api;

import java.util.List;

public record Trace(List<Edge> path, boolean broken) {
    public Trace {
        path = List.copyOf(path);
    }
}
