package org.panelweft.core;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.panelweft.api.*;

import static org.panelweft.core.GraphSnapshot.*;
import static org.panelweft.core.Results.*;

/** Read-only workbench projection of the exact dependency graph and its current issue evidence. */
public final class GraphQuery {
    public record Node(AssetOperations.Caption caption, boolean direct, boolean indirect,
                       boolean reviewed, boolean hasMore) {}

    public record Scene(Map<Ref, Node> nodes, List<Edge> edges, boolean truncated, long revision) {
        public Scene {
            nodes = Collections.unmodifiableMap(new LinkedHashMap<>(nodes));
            edges = List.copyOf(edges);
        }
    }

    private final WriteCoordinator writes;

    public GraphQuery(WriteCoordinator writes) {
        this.writes = writes;
    }

    public CompletionStage<Result<Scene>> load(Query query, Ref center, Set<Direction> directions, int depth,
                                                Set<Ref> expanded, Set<Ref> collapsed, int limit) {
        var search = new Search(center, Set.copyOf(directions), depth, Set.copyOf(expanded), Set.copyOf(collapsed), limit);
        if (directions.isEmpty() || depth < 0 || limit < 1) {
            return CompletableFuture.completedFuture(fail(Code.INVALID_ARGUMENT));
        }
        return read(query, search::read);
    }

    /** Return the union of evidence positions, without enumerating the paths through their joins. */
    public CompletionStage<Result<Set<Edge>>> highlight(Query query, UUID issue, long issueRevision, long dataRevision) {
        if (issue == null || issueRevision < 0 || dataRevision < 0) {
            return CompletableFuture.completedFuture(fail(Code.INVALID_ARGUMENT));
        }
        return read(query, stopped -> {
            if (stopped.getAsBoolean()) return fail(Code.CANCELLED);
            var graph = LinkRepository.snapshot();
            if (graph.dataRevision != dataRevision) return fail(Code.STALE_QUERY);
            var row = IssueRepository.find(issue);
            if (row == null || row.revision() != issueRevision || row.state() == IssueState.RESOLVED
                    || !graph.live.contains(row.key().output())) return fail(Code.STALE_QUERY);
            var edges = new LinkedHashSet<Edge>();
            for (var arc : row.evidence()) {
                if (stopped.getAsBoolean()) return fail(Code.CANCELLED);
                var version = graph.versions.get(arc.output());
                if (version == null || version.linkRevision() != arc.revision()) return fail(Code.STALE_QUERY);
                edges.add(graph.describe(arc));
            }
            return ok(Collections.unmodifiableSet(edges));
        });
    }

    private <T> CompletionStage<Result<T>> read(Query query, Function<BooleanSupplier, Result<T>> projection) {
        var answer = new CompletableFuture<Result<T>>();
        writes.read(query, () -> projection.apply(() -> answer.isCancelled() || !writes.current(query.session())))
                .whenComplete((result, error) -> {
                    if (answer.isCancelled()) return;
                    if (!writes.current(query.session())) answer.complete(fail(Code.SESSION_INVALID));
                    else answer.complete(error == null ? result : storageFailure(error));
                });
        return answer;
    }

    private record Step(Ref ref, Direction direction, int depth) {}
    private record Search(Ref center, Set<Direction> directions, int depth, Set<Ref> expanded, Set<Ref> collapsed,
                          int limit) {
        Result<Scene> read(BooleanSupplier stopped) {
            if (stopped.getAsBoolean()) return fail(Code.CANCELLED);
            var graph = LinkRepository.snapshot();
            if (!graph.assets.containsKey(center.asset())) return fail(Code.ASSET_MISSING);
            if (!graph.versions.containsKey(center)) return fail(Code.VERSION_MISSING);
            var visible = new LinkedHashMap<Ref, Set<Direction>>();
            var arcs = new LinkedHashSet<Arc>();
            var queue = new ArrayDeque<Step>();
            boolean truncated = false;
            // Keep each search in its original direction. A user of an input is not itself an input.
            for (Direction direction : Direction.values()) {
                if (directions.contains(direction)) queue.add(new Step(center, direction, 0));
            }
            visible.put(center, EnumSet.copyOf(directions));
            while (!queue.isEmpty()) {
                if (stopped.getAsBoolean()) return fail(Code.CANCELLED);
                var here = queue.remove();
                if (collapsed.contains(here.ref()) || here.depth() >= depth && !expanded.contains(here.ref())) continue;
                var direction = here.direction();
                var order = Comparator.comparing((Arc arc) -> arc.next(direction), BY_ID)
                        .thenComparingInt(Arc::ordinal);
                var adjacent = graph.edges(here.ref(), direction);
                if (adjacent.isEmpty()) continue;
                for (var arc : adjacent.stream().sorted(order).toList()) {
                    var next = arc.next(direction);
                    if (!visible.containsKey(next) && visible.size() == limit) {
                        truncated = true;
                        continue;
                    }
                    arcs.add(arc);
                    if (visible.computeIfAbsent(next, key -> EnumSet.noneOf(Direction.class)).add(direction)) {
                        queue.add(new Step(next, direction, here.depth() + 1));
                    }
                }
            }
            if (stopped.getAsBoolean()) return fail(Code.CANCELLED);
            var captions = AssetRepository.captions(visible.keySet());
            if (captions.size() != visible.size()) return fail(Code.PERSISTENCE_ERROR);
            var markers = markers(graph, visible.keySet());
            var nodes = new LinkedHashMap<Ref, Node>();
            for (var entry : visible.entrySet()) {
                var ref = entry.getKey();
                var flags = markers.getOrDefault(ref, EnumSet.noneOf(Marker.class));
                boolean more = entry.getValue().stream().flatMap(d -> graph.edges(ref, d).stream())
                        .anyMatch(arc -> !arcs.contains(arc));
                nodes.put(ref, new Node(captions.get(ref), flags.contains(Marker.DIRECT),
                        flags.contains(Marker.INDIRECT), flags.contains(Marker.REVIEWED), more));
            }
            return ok(new Scene(nodes, arcs.stream().map(graph::describe).toList(), truncated, graph.dataRevision));
        }
    }

    private enum Marker { DIRECT, INDIRECT, REVIEWED }

    /** A single output can be both a direct and an indirect user, or retain a different reviewed reason. */
    private static Map<Ref, Set<Marker>> markers(GraphSnapshot graph, Set<Ref> visible) {
        var result = new HashMap<Ref, Set<Marker>>();
        for (var row : IssueRepository.snapshot().values()) {
            var ref = row.key().output();
            if (!visible.contains(ref) || !graph.live.contains(ref) || row.state() == IssueState.RESOLVED) continue;
            var flags = result.computeIfAbsent(ref, key -> EnumSet.noneOf(Marker.class));
            if (row.state() == IssueState.KEPT) {
                flags.add(Marker.REVIEWED);
                continue;
            }
            var resource = row.key().reason().resource();
            for (var arc : row.evidence()) {
                if (!arc.output().equals(ref)) {
                    flags.add(Marker.INDIRECT);
                } else if (arc.input().equals(row.actual())
                        || resource != null && resource.equals(graph.versions.get(arc.input()).resource())) {
                    flags.add(Marker.DIRECT);
                }
            }
        }
        return result;
    }
}
