package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;

/** Immutable, project-local metadata only. One Arc represents one recorded position. */
final class GraphSnapshot {
    record Asset(Kind kind, Ref current, boolean active, long currentEpoch, long activeEpoch) {}
    record Version(Ref ref, long number, long linkRevision, Access content, long contentRound,
                   ResourceId resource, Access image, long failureRound) {
        Access access() {
            if (broken(content)) return content;
            if (resource != null && image != Access.AVAILABLE) return image;
            return content;
        }
    }
    record Arc(Ref output, long revision, int ordinal, Link link) {
        Ref input() { return link.input(); }
        Ref next(Direction direction) { return direction == Direction.INPUTS ? input() : output; }
    }

    static final Comparator<Ref> BY_ID = Comparator.comparing((Ref ref) -> ref.asset().value().toString())
            .thenComparing(ref -> ref.version().value().toString());

    final long revision;
    final long dataRevision;
    final Map<AssetId, Asset> assets;
    final Map<Ref, Version> versions;
    final Map<Ref, List<Arc>> out;
    final Map<Ref, List<Arc>> users;
    final Set<Ref> live;

    GraphSnapshot(long revision, long dataRevision, Map<AssetId, Asset> assets,
                  Map<Ref, Version> versions, Map<Ref, List<Arc>> links) {
        this.revision = revision;
        this.dataRevision = dataRevision;
        this.assets = Map.copyOf(assets);
        this.versions = Map.copyOf(versions);
        out = freeze(links);
        var reverse = new HashMap<Ref, List<Arc>>();
        for (var edges : out.values()) {
            for (var edge : edges) reverse.computeIfAbsent(edge.input(), k -> new ArrayList<>()).add(edge);
        }
        users = freeze(reverse);
        var roots = assets.values().stream().filter(Asset::active).map(Asset::current).toList();
        live = Set.copyOf(reachable(roots, Direction.INPUTS));
    }

    static boolean broken(Access access) {
        return access == Access.MISSING || access == Access.CORRUPT || access == Access.DENIED;
    }

    private static Map<Ref, List<Arc>> freeze(Map<Ref, List<Arc>> lists) {
        var copy = new HashMap<Ref, List<Arc>>();
        lists.forEach((ref, edges) -> copy.put(ref, List.copyOf(edges)));
        return Map.copyOf(copy);
    }

    List<Arc> edges(Ref ref, Direction direction) {
        return (direction == Direction.INPUTS ? out : users).getOrDefault(ref, List.of());
    }

    Set<Ref> reachable(Collection<Ref> seeds, Direction direction) {
        var visited = new HashSet<>(seeds);
        var queue = new ArrayDeque<>(visited);
        while (!queue.isEmpty()) {
            for (var edge : edges(queue.remove(), direction)) {
                if (visited.add(edge.next(direction))) queue.add(edge.next(direction));
            }
        }
        return visited;
    }

    Edge describe(Arc arc) {
        var actual = versions.get(arc.input());
        var asset = assets.get(arc.input().asset());
        var pointer = asset == null ? null : asset.current();
        var current = pointer == null ? null : versions.get(pointer);
        return new Edge(arc.output(), arc.link(), actual == null ? null : actual.number(), pointer,
                current == null ? null : current.number(), live.contains(arc.output()),
                actual == null ? Access.MISSING : actual.access());
    }

    boolean broken(Arc arc) {
        var actual = versions.get(arc.input());
        var asset = assets.get(arc.input().asset());
        return actual == null || broken(actual.access()) || asset == null || !versions.containsKey(asset.current())
                || arc.link().sourceNovel() != null && !versions.containsKey(arc.link().sourceNovel());
    }

    /** Three colours: absent = white, nonnegative = stack index, -1 = black. */
    Problem cycle() {
        var colours = new HashMap<Ref, Integer>();
        var stack = new ArrayList<Frame>();
        for (var start : out.keySet()) {
            if (colours.containsKey(start)) continue;
            colours.put(start, 0);
            stack.add(new Frame(start));
            while (!stack.isEmpty()) {
                var frame = stack.getLast();
                var adjacent = edges(frame.node, Direction.INPUTS);
                if (frame.index == adjacent.size()) {
                    colours.put(frame.node, -1);
                    stack.removeLast();
                    continue;
                }
                var edge = adjacent.get(frame.index++);
                Integer index = colours.get(edge.input());
                if (index == null) {
                    colours.put(edge.input(), stack.size());
                    stack.add(new Frame(edge.input()));
                } else if (index >= 0) {
                    var path = new ArrayList<Ref>();
                    for (int i = index; i < stack.size(); i++) path.add(stack.get(i).node);
                    path.add(edge.input());
                    return new Problem(Code.REFERENCE_CYCLE, "制作引用形成闭环", edge.link().position(),
                            UUID.randomUUID(), List.of(), List.of(), path, List.of(), null);
                }
            }
        }
        return null;
    }

    private static final class Frame {
        final Ref node;
        int index;
        Frame(Ref node) { this.node = node; }
    }
}
