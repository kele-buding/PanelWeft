package org.panelweft.core;

import java.util.*;
import java.util.function.BooleanSupplier;
import org.panelweft.api.*;

import static org.panelweft.core.GraphSnapshot.*;
import static org.panelweft.core.Results.*;

/** Depth, then lexicographic position order. Hold only this page and the current stack. */
final class TraceCursor {
    private final GraphSnapshot graph;
    private final Direction direction;
    private final Map<Ref, List<Arc>> adjacent;
    private final Set<Ref> targets;
    private final Map<Ref, Integer> distance = new HashMap<>();
    private final Comparator<Arc> order;
    private final Map<Ref, List<Arc>> sorted = new HashMap<>();

    TraceCursor(GraphSnapshot graph, Direction direction) {
        this(graph, direction, direction == Direction.INPUTS ? graph.out : graph.users, Set.of());
    }

    TraceCursor(GraphSnapshot graph, Collection<Arc> evidence, Set<Ref> targets) {
        this(graph, Direction.INPUTS, new HashMap<>(), targets);
        var users = new HashMap<Ref, List<Ref>>();
        for (var arc : evidence) {
            adjacent.computeIfAbsent(arc.output(), key -> new ArrayList<>()).add(arc);
            users.computeIfAbsent(arc.input(), key -> new ArrayList<>()).add(arc.output());
        }
        var queue = new ArrayDeque<>(targets);
        targets.forEach(r -> distance.put(r, 0));
        while (!queue.isEmpty()) {
            var here = queue.remove();
            for (var output : users.getOrDefault(here, List.of())) {
                if (distance.putIfAbsent(output, distance.get(here) + 1) == null) queue.add(output);
            }
        }
    }

    private TraceCursor(GraphSnapshot graph, Direction direction, Map<Ref, List<Arc>> edges, Set<Ref> targets) {
        this.graph = graph;
        this.direction = direction;
        this.adjacent = edges;
        this.targets = targets;
        order = Comparator.comparing((Arc edge) -> edge.next(direction), BY_ID)
                .thenComparing(edge -> edge.link().position()).thenComparing(edge -> edge.link().use().name())
                .thenComparingInt(Arc::ordinal);
    }

    private List<Arc> neighbors(Ref ref) {
        return sorted.computeIfAbsent(ref, key -> adjacent.getOrDefault(key, List.of()).stream().sorted(order).toList());
    }

    Result<Batch<Trace>> page(Window window, Ref start, BooleanSupplier active) {
        long revision = graph.dataRevision;
        if (window.revision() != null && window.revision() != revision) return fail(Code.STALE_QUERY);
        if (!graph.assets.containsKey(start.asset())) return fail(Code.ASSET_MISSING);
        if (!graph.versions.containsKey(start)) return fail(Code.VERSION_MISSING);
        var items = new ArrayList<Trace>();
        var stack = new ArrayList<Frame>();
        var path = new ArrayList<Arc>();
        int skip = window.offset();
        int first = Math.max(1, distance.getOrDefault(start, 1));
        int visited = 0;
        for (int depth = first; depth <= graph.versions.size(); depth++) {
            boolean deeper = false;
            stack.add(new Frame(neighbors(start)));
            while (!stack.isEmpty()) {
                if ((visited++ & 1023) == 0 && !active.getAsBoolean()) return fail(Code.SESSION_INVALID);
                var frame = stack.getLast();
                if (frame.index == frame.edges.size()) {
                    stack.removeLast();
                    if (!path.isEmpty()) path.removeLast();
                    continue;
                }
                var edge = frame.edges.get(frame.index++);
                var next = edge.next(direction);
                boolean canExtend = graph.versions.containsKey(next) && adjacent.containsKey(next)
                        && !adjacent.get(next).isEmpty();
                if (stack.size() < depth) {
                    if (!canExtend) continue;
                    if (!targets.isEmpty() && distance.getOrDefault(next, Integer.MAX_VALUE) > depth - stack.size()) {
                        deeper = true;
                        continue;
                    }
                    path.add(edge);
                    stack.add(new Frame(neighbors(next)));
                    continue;
                }
                deeper |= canExtend;
                if (!targets.isEmpty() && !targets.contains(next)) continue;
                if (skip > 0) {
                    skip--;
                    continue;
                }
                if (items.size() == window.limit()) {
                    return ok(new Batch<>(window.query(), items, Math.addExact(window.offset(), items.size()), revision));
                }
                path.add(edge);
                items.add(new Trace(path.stream().map(graph::describe).toList(),
                        path.stream().anyMatch(graph::broken)));
                path.removeLast();
            }
            if (!deeper) break;
        }
        return ok(new Batch<>(window.query(), items, null, revision));
    }

    private static final class Frame {
        final List<Arc> edges;
        int index;
        Frame(List<Arc> edges) { this.edges = edges; }
    }
}
