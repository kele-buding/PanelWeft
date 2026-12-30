package org.panelweft.app;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;
import org.panelweft.core.GraphQuery;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.app.GraphLayout.*;

class GraphLayoutTest {
    private static Ref ref(int value) {
        return new Ref(new AssetId(new UUID(0, value)), new VersionId(new UUID(1, value)));
    }

    private static Edge edge(Ref input, Ref output) {
        return new Edge(output, new Link(input, Use.MATERIAL, "素材", null, null, null),
                1L, input, 1L, true, Access.AVAILABLE);
    }

    private static List<Ref> versions(int count) {
        return IntStream.range(0, count).mapToObj(GraphLayoutTest::ref).toList();
    }

    private static void verify(GraphLayout layout, Collection<Ref> visible, List<Edge> edges) {
        assertEquals(new HashSet<>(visible), layout.positions().keySet());
        var placed = new ArrayList<Point>();
        for (var point : layout.positions().values()) {
            assertTrue(point.x() >= 0 && point.x() + WIDTH <= layout.width());
            assertTrue(point.y() >= 0 && point.y() + HEIGHT <= layout.height());
            assertTrue(point.right() <= layout.width() && point.bottom() <= layout.height());
            for (var other : placed) {
                assertTrue(Math.abs(point.x() - other.x()) >= WIDTH + GAP_X
                        || Math.abs(point.y() - other.y()) >= HEIGHT + GAP_Y);
                assertTrue(point.right() + GAP_X <= other.x() || other.right() + GAP_X <= point.x()
                        || point.bottom() + GAP_Y <= other.y() || other.bottom() + GAP_Y <= point.y());
            }
            placed.add(point);
        }
        for (var edge : edges) {
            var from = layout.positions().get(edge.link().input());
            var to = layout.positions().get(edge.output());
            assertTrue(from.x() + WIDTH + GAP_X <= to.x());
        }
    }

    private static GraphQuery.Node node(Ref ref, Kind kind) {
        var caption = new Caption(ref, kind, "版本", 1, true, true);
        return new GraphQuery.Node(caption, false, false, false, false);
    }

    private static Edge panel(Ref frame, Ref page, Position position) {
        return new Edge(page, new Link(frame, Use.PANEL, position.name(), null, null, null),
                1L, frame, 1L, true, Access.AVAILABLE);
    }

    @Test void pictureHeightsAndSlotOrderAreUsedByCenteringClippingAndHitTesting() {
        var top = ref(4);
        var bottom = ref(3);
        var page = ref(5);
        var nodes = Map.of(ref(0), node(ref(0), Kind.SHOT), ref(1), node(ref(1), Kind.CHARACTER),
                ref(2), node(ref(2), Kind.SHOT), top, node(top, Kind.FRAME),
                bottom, node(bottom, Kind.FRAME), page, node(page, Kind.PAGE));
        var edges = List.of(edge(ref(0), top), edge(ref(1), top), edge(ref(1), bottom), edge(ref(2), bottom),
                panel(top, page, Position.TOP), panel(bottom, page, Position.BOTTOM));
        var graph = compute(page, nodes, edges);
        verify(graph, nodes.keySet(), edges);
        var a = graph.positions().get(top);
        var b = graph.positions().get(bottom);
        var merged = graph.positions().get(page);
        assertEquals(HEIGHT + PREVIEW, a.height());
        assertEquals(HEIGHT, graph.positions().get(ref(1)).height());
        assertTrue(a.bottom() + GAP_Y <= b.y());
        assertEquals((a.centerY() + b.centerY()) / 2, merged.centerY());
        assertEquals(merged.centerY(), graph.positions().get(ref(1)).centerY());
        assertEquals(top, graph.hit(a.centerX(), a.bottom() - 2));
        assertNull(graph.hit(a.centerX(), a.bottom() + 2));
        assertTrue(a.intersects(a.x(), a.bottom() - 2, a.right(), a.bottom() + 5));
        assertFalse(a.intersects(a.x(), a.bottom() + 1, a.right(), a.bottom() + 5));
        assertEquals(graph, compute(page, nodes, edges.reversed()));
    }

    @Test void multipleFlagsReserveAnExtraLineAndLongLinksAvoidTheInterveningPreview() {
        var combined = new GraphQuery.Node(new Caption(ref(1), Kind.IMAGE, "旧色稿", 1, false, false),
                true, true, true, true);
        var nodes = Map.of(ref(0), node(ref(0), Kind.SCRIPT), ref(1), combined, ref(2), node(ref(2), Kind.PAGE));
        var edges = List.of(edge(ref(0), ref(1)), edge(ref(1), ref(2)), edge(ref(0), ref(2)));
        var graph = compute(ref(1), nodes, edges);
        verify(graph, nodes.keySet(), edges);
        var picture = graph.positions().get(ref(1));
        assertEquals(HEIGHT + PREVIEW + EXTRA_LINE, picture.height());
        var lane = graph.lanes().get(new Pair(ref(0), ref(2)));
        assertNotNull(lane);
        assertTrue(lane < picture.y() || lane > picture.bottom());
        assertEquals(1, graph.lanes().size());
    }

    @Test void onlyVisibleVersionsAffectBoundsEvenWithAbsentCenterAndHiddenEndpoints() {
        assertEquals(new GraphLayout(Map.of(), 0, 0), compute(ref(1), List.of(), List.of()));
        var node = ref(0);
        var layout = compute(ref(1), List.of(node, node), List.of(edge(node, ref(2))));
        assertEquals(new GraphLayout(Map.of(node, new Point(0, 0)), WIDTH, HEIGHT), layout);
        assertThrows(UnsupportedOperationException.class, () -> layout.positions().clear());
    }

    @Test void diamondKeepsBothHistoricalInputsAndBalancesTheForkAndJoin() {
        var start = ref(0);
        var first = ref(1);
        var second = new Ref(first.asset(), new VersionId(new UUID(2, 1)));
        var end = ref(2);
        var nodes = List.of(start, first, second, end);
        var edges = new ArrayList<>(List.of(edge(start, first), edge(start, second), edge(second, end),
                new Edge(end, new Link(first, Use.PANEL, "TOP", null, null, null),
                        1L, second, 2L, true, Access.MISSING)));
        var graph = compute(end, nodes, edges);
        verify(graph, nodes, edges);
        var points = graph.positions();
        assertEquals(points.get(first).x(), points.get(second).x());
        assertEquals(points.get(start).y(), points.get(end).y());
        assertEquals((HEIGHT + GAP_Y) / 2, points.get(end).y());
        assertEquals(3 * WIDTH + 2 * GAP_X, graph.width());
        edges.add(new Edge(end, new Link(first, Use.PANEL, "BOTTOM", null, null, null),
                1L, second, 2L, true, Access.MISSING));
        assertEquals(graph, compute(end, nodes.reversed(), edges.reversed()));
    }

    @Test void shortBranchesStayNearSelectedVersionAndBarycentersUncrossOppositeUuidOrder() {
        var nodes = versions(8);
        var links = List.of(edge(ref(0), ref(1)), edge(ref(0), ref(2)), edge(ref(1), ref(4)),
                edge(ref(2), ref(3)), edge(ref(4), ref(5)), edge(ref(3), ref(5)),
                edge(ref(6), ref(5)), edge(ref(5), ref(7)));
        var graph = compute(ref(5), nodes, links);
        verify(graph, nodes, links);
        var points = graph.positions();
        assertEquals(points.get(ref(3)).x(), points.get(ref(6)).x());
        assertEquals(points.get(ref(1)).y() < points.get(ref(2)).y(),
                points.get(ref(4)).y() < points.get(ref(3)).y());
    }

    @Test void cycleAndSelfLoopStayBoundedAndDoNotFlattenAdjacentAcyclicEdges() {
        var nodes = versions(6);
        var links = List.of(edge(ref(0), ref(1)), edge(ref(1), ref(2)), edge(ref(2), ref(3)),
                edge(ref(3), ref(1)), edge(ref(3), ref(3)), edge(ref(1), ref(4)));
        var graph = compute(ref(2), nodes, links);
        verify(graph, nodes, List.of(links.getFirst(), links.getLast()));
        assertEquals(graph.positions().get(ref(1)).x(), graph.positions().get(ref(2)).x());
        assertEquals(graph.positions().get(ref(1)).x(), graph.positions().get(ref(3)).x());
        assertEquals(graph, compute(ref(2), nodes.reversed(), links.reversed()));
    }

    @Test void deterministicDenseLayersPreserveGapsDirectionAndOrderAcrossRefreshes() {
        for (int n : new int[]{10, 100, 500}) {
            var nodes = new ArrayList<>(versions(n));
            var links = new ArrayList<Edge>();
            int width = (int) Math.sqrt(n);
            for (int i = 1; i < n; i++) {
                int layer = (i - 1) / width;
                if (layer == 0) {
                    links.add(edge(ref(0), ref(i)));
                } else {
                    int previous = 1 + (layer - 1) * width;
                    for (int j = 0; j < Math.min(11, width); j++) {
                        links.add(edge(ref(previous + (i - 1 + j) % width), ref(i)));
                    }
                }
            }
            if (n == 500) assertTrue(links.size() >= 5000);
            long start = System.nanoTime();
            var graph = compute(ref(0), nodes, links);
            long elapsed = System.nanoTime() - start;
            System.out.printf(Locale.ROOT, "GraphLayout: %d nodes, %d edges, %.3f ms%n", n, links.size(), elapsed / 1e6);
            verify(graph, nodes, links);
            Collections.shuffle(nodes, new Random(17));
            Collections.shuffle(links, new Random(31));
            assertEquals(graph, compute(ref(0), nodes, links));
        }
    }

    @Test void wideFanOutUsesBalancedSubcolumnsAndDeepChainsDoNotRecurse() {
        var nodes = versions(500);
        var star = nodes.stream().skip(1).map(n -> edge(ref(0), n)).toList();
        var graph = compute(ref(0), nodes, star);
        verify(graph, nodes, star);
        assertTrue(graph.height() <= 27 * (HEIGHT + GAP_Y) - GAP_Y);
        assertTrue(graph.width() <= 20 * (WIDTH + GAP_X) - GAP_X);
        var chain = versions(5000);
        var path = IntStream.range(1, chain.size()).mapToObj(i -> edge(ref(i - 1), ref(i))).toList();
        var line = compute(ref(2500), chain, path);
        assertEquals(chain.size(), line.positions().size());
        assertEquals(HEIGHT, line.height());
        assertEquals(chain.size() * (WIDTH + GAP_X) - GAP_X, line.width());
    }

    @Test void automaticViewKeepsTheAnchorAndItsNeighbourReadableWhileExplicitFitShowsAll() {
        var start = ref(0);
        var next = ref(1);
        var end = ref(2);
        var graph = compute(start, List.of(start, next, end), List.of(edge(start, next), edge(next, end)));
        for (var anchor : List.of(start, next, end)) {
            var automatic = graph.viewport(517, 435, anchor, true);
            var selected = graph.positions().get(anchor);
            var neighbor = graph.positions().get(next);
            assertEquals(.85, automatic.scale());
            for (var point : List.of(selected, neighbor)) {
                assertTrue(automatic.x() + automatic.scale() * point.x() >= 0);
                assertTrue(automatic.x() + automatic.scale() * point.right() <= 517);
            }
            var fitted = graph.viewport(517, 435, anchor, false);
            assertTrue(fitted.scale() < automatic.scale());
            assertTrue(fitted.x() > 0 && fitted.x() + graph.width() * fitted.scale() <= 517);
        }
        assertEquals(graph.viewport(1050, 600, end, false), graph.viewport(1050, 600, start, true));
    }

    @Test void combinedMarkersAndHistoricalStatusAreDistinctFromTheSelection() {
        var all = new GraphQuery.Node(new Caption(ref(1), Kind.PROP, "旧稿", 1, false, false),
                true, true, true, false);
        assertEquals("已停用 · 历史版本 · 直接影响 · 间接影响 · 已复核（保留）", GraphStatus.describe(all));
        assertEquals("已启用 · 当前版本", GraphStatus.describe(node(ref(2), Kind.IMAGE)));
    }

    @Test void interruptionDuringLayoutAbortsWithoutClearingTheWorkersFlag() {
        var edges = new AbstractList<Edge>() {
            @Override public Edge get(int index) {
                if (index == 1) Thread.currentThread().interrupt();
                return edge(ref(index), ref(index + 1));
            }
            @Override public int size() { return 4; }
        };
        try {
            assertThrows(CancellationException.class, () -> compute(ref(0), versions(5), edges));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
