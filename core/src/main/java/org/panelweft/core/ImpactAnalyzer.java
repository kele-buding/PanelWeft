package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;

import static org.panelweft.core.GraphSnapshot.*;

/** Compare the two reachable subgraphs. One traversal per reason, never a product of paths. */
final class ImpactAnalyzer {
    private ImpactAnalyzer() {}

    // Shared originals have a single trigger even when several different versions own the file.
    record Reason(IssueKind kind, Ref actual, Ref target, ResourceId resource, long epoch) {}
    record Key(Ref output, Reason reason) {}
    record Finding(Ref actual, Set<Arc> evidence) {}
    record Analysis(Set<Ref> outputs, Map<Key, Finding> findings) {}

    static Analysis analyze(GraphSnapshot before, GraphSnapshot after) {
        if (before == null) return scan(after, after.live);
        var seeds = new HashSet<Ref>();
        for (var ref : after.versions.keySet()) {
            if (!Objects.equals(before.assets.get(ref.asset()), after.assets.get(ref.asset()))
                    || !Objects.equals(before.versions.get(ref), after.versions.get(ref))
                    || !Objects.equals(before.out.get(ref), after.out.get(ref))
                    || before.live.contains(ref) != after.live.contains(ref)) {
                seeds.add(ref);
            }
        }
        var affected = after.reachable(seeds, Direction.USERS);
        affected.addAll(before.reachable(seeds, Direction.USERS));
        // Historical outputs keep their last recorded evidence and decisions. Visibility uses live roots.
        affected.retainAll(after.live);
        return scan(after, affected);
    }

    static Analysis scan(GraphSnapshot graph, Set<Ref> outputs) {
        var upstream = graph.reachable(outputs, Direction.INPUTS);
        var triggers = new HashMap<Reason, Set<Ref>>();
        for (var ref : upstream) {
            var asset = graph.assets.get(ref.asset());
            var version = graph.versions.get(ref);
            if (version == null || asset == null || !graph.users.containsKey(ref)) continue;
            if (!asset.current().equals(ref)) {
                triggers.put(new Reason(IssueKind.CHANGED, ref, asset.current(), null, asset.currentEpoch()), Set.of(ref));
            }
            if (!asset.active()) {
                triggers.put(new Reason(IssueKind.DISABLED, ref, null, null, asset.activeEpoch()), Set.of(ref));
            }
            if (broken(version.content())) {
                triggers.put(new Reason(IssueKind.BROKEN, ref, null, null, version.contentRound()), Set.of(ref));
            }
            if (version.resource() != null && broken(version.image())) {
                var key = new Reason(IssueKind.BROKEN, null, null, version.resource(), version.failureRound());
                triggers.computeIfAbsent(key, ignored -> new HashSet<>()).add(ref);
            }
        }
        var findings = new HashMap<Key, Finding>();
        for (var entry : triggers.entrySet()) {
            var sources = entry.getValue();
            var queue = new ArrayDeque<>(sources);
            var visited = new HashSet<>(sources);
            var dag = new HashMap<Ref, List<Arc>>();
            while (!queue.isEmpty()) {
                for (var edge : graph.edges(queue.remove(), Direction.USERS)) {
                    if (!upstream.contains(edge.output())) continue;
                    // Keep the second position even when the user was already enqueued.
                    dag.computeIfAbsent(edge.output(), ignored -> new ArrayList<>()).add(edge);
                    if (visited.add(edge.output())) queue.add(edge.output());
                }
            }
            for (var output : dag.keySet()) {
                if (outputs.contains(output)) {
                    findings.put(new Key(output, entry.getKey()), collect(output, sources, dag));
                }
            }
        }
        return new Analysis(outputs, findings);
    }

    private static Finding collect(Ref output, Set<Ref> sources, Map<Ref, List<Arc>> dag) {
        var queue = new ArrayDeque<Ref>();
        var visited = new HashSet<Ref>();
        var evidence = new HashSet<Arc>();
        queue.add(output);
        Ref first = null;
        while (!queue.isEmpty()) {
            for (var edge : dag.getOrDefault(queue.remove(), List.of())) {
                evidence.add(edge);
                var input = edge.input();
                if (!visited.add(input)) continue;
                if (sources.contains(input) && (first == null || BY_ID.compare(input, first) < 0)) first = input;
                if (dag.containsKey(input)) queue.add(input);
            }
        }
        return new Finding(Objects.requireNonNull(first), Set.copyOf(evidence));
    }
}
