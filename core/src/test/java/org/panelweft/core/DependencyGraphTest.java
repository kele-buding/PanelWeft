package org.panelweft.core;

import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.core.GraphSnapshot.*;
import static org.panelweft.core.ImpactAnalyzer.*;

/** Independent enumeration is intentionally limited to tiny graphs. All generators are deterministic. */
class DependencyGraphTest {
    private static final Query QUERY = new Query(new Session(new ProjectId(new UUID(1, 1)),
            new SessionId(new UUID(2, 1))), new UUID(3, 1));
    private static final Window FIRST = new Window(QUERY, 0, 25, null);

    private static Ref ref(int n, int version) {
        return new Ref(new AssetId(new UUID(0, n)), new VersionId(new UUID(n, version)));
    }

    private static final class Fixture {
        final Map<AssetId, Asset> assets = new HashMap<>();
        final Map<Ref, Version> versions = new HashMap<>();
        final Map<Ref, List<Arc>> links = new HashMap<>();

        void version(int n, int number, boolean active, ResourceId broken) {
            Ref r = ref(n, number);
            versions.put(r, new Version(r, number, 0, Access.AVAILABLE, 0, broken,
                    broken == null ? Access.AVAILABLE : Access.MISSING, broken == null ? 0 : 1));
            assets.put(r.asset(), new Asset(Kind.FRAME, r, active, number, 1));
        }

        void link(int from, int to) {
            Ref output = ref(from, 1);
            var edges = links.computeIfAbsent(output, ignored -> new ArrayList<>());
            var link = new Link(ref(to, 1), Use.MATERIAL, "p" + edges.size(), null, null, null);
            edges.add(new Arc(output, 0, edges.size(), link));
        }

        GraphSnapshot graph() {
            return new GraphSnapshot(2, 3, assets, versions, links);
        }
    }

    @Test
    void longStackAndJointCycleUseConcreteVersions() {
        Fixture f = new Fixture();
        f.version(0, 1, true, null);
        var one = f.graph();
        assertNull(one.cycle());
        assertTrue(analyze(null, one).findings().isEmpty());
        assertTrue(new TraceCursor(one, Direction.INPUTS).page(FIRST, ref(0, 1), () -> true).value().items().isEmpty());
        for (int i = 1; i < 12_000; i++) {
            f.version(i, 1, true, null);
            f.link(i, i - 1);
        }
        assertNull(f.graph().cycle());
        f.link(0, 11_999);
        var cycle = f.graph().cycle();
        assertEquals(Code.REFERENCE_CYCLE, cycle.code());
        assertEquals(12_001, cycle.cycle().size());
        assertEquals(cycle.cycle().getFirst(), cycle.cycle().getLast());
        assertNotNull(cycle.location());

        Fixture batch = new Fixture();
        batch.version(1, 1, true, null);
        batch.version(2, 1, true, null);
        batch.link(1, 2);
        assertNull(batch.graph().cycle());
        var first = batch.links.remove(ref(1, 1));
        batch.link(2, 1);
        assertNull(batch.graph().cycle());
        batch.links.put(ref(1, 1), first);
        assertEquals(3, batch.graph().cycle().cycle().size());
    }

    @Test
    void disabledHistoryEntersAndLeavesTheLiveClosureWithItsLastRoot() {
        Fixture f = new Fixture();
        f.version(0, 1, true, null);
        f.version(0, 2, true, null);
        f.version(1, 1, false, null);
        f.version(1, 2, false, null);
        f.version(2, 1, true, null);
        f.link(1, 0);
        f.link(2, 1);
        f.link(2, 1);
        var enabled = f.graph();
        assertEquals(Set.of(ref(0, 1), ref(0, 2), ref(1, 1), ref(2, 1)), enabled.live);
        var findings = analyze(null, enabled).findings();
        assertEquals(4, findings.size());
        var reason = new Reason(IssueKind.CHANGED, ref(0, 1), ref(0, 2), null, 2);
        var paths = findings.get(new Key(ref(2, 1), reason)).evidence();
        assertEquals(3, paths.size());
        f.version(2, 1, false, null);
        var disabled = f.graph();
        assertEquals(Set.of(ref(0, 2)), disabled.live);
        assertTrue(analyze(enabled, disabled).findings().isEmpty());
        assertEquals(findings, analyze(disabled, enabled).findings());
    }

    @Test
    void diagnosticRetainsTwoMissingPositionsAndTheOtherReadablePath() {
        Fixture f = new Fixture();
        for (int i = 1; i <= 3; i++) f.version(i, 1, true, null);
        f.version(1, 2, true, null);
        f.link(3, 1);
        f.link(3, 2);
        f.link(3, 1);
        f.versions.remove(ref(1, 1));
        var graph = f.graph();
        var items = new TraceCursor(graph, Direction.INPUTS).page(FIRST, ref(3, 1), () -> true).value().items();
        assertEquals(3, items.size());
        assertFalse(items.getLast().broken());
        for (var path : items.subList(0, 2)) {
            assertTrue(path.broken());
            var e = path.path().getFirst();
            assertEquals(ref(1, 1), e.link().input());
            assertNull(e.actualNumber());
            assertEquals(2, e.currentNumber());
            assertEquals(Access.MISSING, e.access());
        }
        var missing = f.versions.remove(ref(1, 2));
        f.versions.put(ref(1, 1), new Version(ref(1, 1), 1, 0, Access.AVAILABLE, 0, null, Access.AVAILABLE, 0));
        var brokenPointer = f.graph();
        var edge = brokenPointer.out.get(ref(3, 1)).getFirst();
        assertTrue(brokenPointer.broken(edge));
        assertEquals(1, brokenPointer.describe(edge).actualNumber());
        assertNull(brokenPointer.describe(edge).currentNumber());
        assertEquals(missing.ref(), brokenPointer.describe(edge).currentInput());
    }

    @Test
    void fixedSeedEnumerationChecksEveryCausePositionAndPathInBothDirections() {
        Random rng = new Random(0x50414e454cL);
        var missing = new ResourceId(new UUID(9, 42));
        for (int round = 0; round < 200; round++) {
            Fixture f = new Fixture();
            int n = 2 + rng.nextInt(7);
            for (int i = 0; i < n; i++) {
                boolean active = rng.nextBoolean();
                f.version(i, 1, active, rng.nextInt(5) == 0 ? missing : null);
                if (rng.nextBoolean()) f.version(i, 2, active, null);
                if (i > 0) {
                    int count = rng.nextInt(4);
                    for (int edge = 0; edge < count; edge++) f.link(i, rng.nextInt(i));
                }
            }
            var before = f.graph();
            verifyBruteForce(before, round);
            f.link(n - 1, 0);
            f.version(0, 2, false, null);
            var after = f.graph();
            verifyBruteForce(after, round);
            var actual = new HashMap<>(analyze(null, before).findings());
            var delta = analyze(before, after);
            actual.keySet().removeIf(key -> delta.outputs().contains(key.output()) || !after.live.contains(key.output()));
            actual.putAll(delta.findings());
            assertEquals(analyze(null, after).findings(), actual, "revision " + round);
        }
    }

    /** Visit every path, including joins and parallel edges, with no reverse index or visited pruning. */
    private static void enumerate(GraphSnapshot g, Ref start, List<Arc> prefix, List<List<Arc>> paths) {
        for (var arc : g.out.getOrDefault(start, List.of())) {
            var path = new ArrayList<>(prefix);
            path.add(arc);
            paths.add(path);
            enumerate(g, arc.input(), path, paths);
        }
    }

    private static void verifyBruteForce(GraphSnapshot g, int round) {
        var live = new HashSet<Ref>();
        for (var a : g.assets.values()) {
            if (!a.active()) continue;
            live.add(a.current());
            var paths = new ArrayList<List<Arc>>();
            enumerate(g, a.current(), List.of(), paths);
            for (var path : paths) live.add(path.getLast().input());
        }
        assertEquals(live, g.live);
        var evidence = new HashMap<Key, Set<Arc>>();
        var endpoints = new HashMap<Key, Ref>();
        var reverse = new HashMap<Ref, Set<List<Edge>>>();
        for (var output : g.versions.keySet()) {
            var paths = new ArrayList<List<Arc>>();
            enumerate(g, output, List.of(), paths);
            var expected = new HashSet<List<Edge>>();
            for (var path : paths) {
                var actual = path.getLast().input();
                var edges = path.stream().map(g::describe).toList();
                expected.add(edges);
                reverse.computeIfAbsent(actual, ignored -> new HashSet<>()).add(edges.reversed());
                if (!live.contains(output)) continue;
                var asset = g.assets.get(actual.asset());
                var version = g.versions.get(actual);
                var reasons = new ArrayList<Reason>();
                if (!asset.active()) reasons.add(new Reason(IssueKind.DISABLED, actual, null, null, 1));
                if (!asset.current().equals(actual)) {
                    reasons.add(new Reason(IssueKind.CHANGED, actual, asset.current(), null, 2));
                }
                if (version.resource() != null) reasons.add(new Reason(IssueKind.BROKEN, null, null, version.resource(), 1));
                for (var reason : reasons) {
                    var key = new Key(output, reason);
                    evidence.computeIfAbsent(key, ignored -> new HashSet<>()).addAll(path);
                    endpoints.merge(key, actual, (a, b) -> BY_ID.compare(a, b) < 0 ? a : b);
                }
            }
            assertPaths(new TraceCursor(g, Direction.INPUTS), output, expected);
        }
        for (var ref : g.versions.keySet()) {
            assertPaths(new TraceCursor(g, Direction.USERS), ref, reverse.getOrDefault(ref, Set.of()));
        }
        var actual = analyze(null, g).findings();
        assertEquals(evidence.keySet(), actual.keySet(), "round " + round);
        actual.forEach((key, row) -> {
            assertEquals(evidence.get(key), row.evidence());
            assertEquals(endpoints.get(key), row.actual());
        });
    }

    private static void assertPaths(TraceCursor cursor, Ref start, Set<List<Edge>> expected) {
        var window = new Window(QUERY, 0, 3, null);
        var actual = new ArrayList<Trace>();
        while (true) {
            var page = cursor.page(window, start, () -> true).value();
            actual.addAll(page.items());
            if (page.nextOffset() == null) break;
            window = new Window(QUERY, page.nextOffset(), 3, page.revision());
        }
        assertEquals(expected.size(), actual.size());
        assertEquals(expected, actual.stream().map(Trace::path).collect(Collectors.toSet()));
    }

    @Test
    void observeWideGraphsWithoutEnumeratingThePathProduct() {
        for (int n : List.of(10, 100, 500, 1_000)) {
            Fixture f = new Fixture();
            for (int i = 0; i < n; i++) f.version(i, 1, true, null);
            int middle = Math.max(2, n / 5);
            for (int i = 1; i < middle; i++) f.link(i, 0);
            for (int i = middle; i < n; i++) {
                for (int k = 0; k < 6; k++) f.link(i, 1 + (i + k) % (middle - 1));
            }
            var before = f.graph();
            f.version(0, 2, true, null);
            long start = System.nanoTime();
            var after = f.graph();
            assertNull(after.cycle());
            var delta = analyze(before, after);
            long computed = System.nanoTime();
            var result = new TraceCursor(after, Direction.USERS).page(FIRST, ref(0, 1), () -> true);
            long end = System.nanoTime();
            assertEquals(n - 1, delta.findings().size());
            int edges = (middle - 1) + 6 * (n - middle);
            assertEquals(Math.min(edges, FIRST.limit()), result.value().items().size());
            System.out.printf(Locale.ROOT, "Graph assets=%d versions=%d edges=%d outputs=%d computeMs=%.3f firstPageMs=%.3f%n",
                    n, after.versions.size(), edges, delta.findings().size(), (computed - start) / 1e6, (end - computed) / 1e6);
        }
    }
}
