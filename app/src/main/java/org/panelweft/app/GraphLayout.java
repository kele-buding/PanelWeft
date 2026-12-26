package org.panelweft.app;

import org.panelweft.api.Edge;
import org.panelweft.api.Ref;

import java.util.*;
import java.util.concurrent.CancellationException;

/** Geometry only. The view keeps the original edges, including distinct uses of the same version. */
record GraphLayout(Map<Ref, Point> positions, double width, double height) {
    static final double WIDTH = 190, HEIGHT = 88, GAP_X = 78, GAP_Y = 24;
    record Point(double x, double y) {}

    GraphLayout {
        positions = Collections.unmodifiableMap(new LinkedHashMap<>(positions));
    }

    private static final class Vertex {
        final Ref ref;
        final Set<Vertex> inputs = new LinkedHashSet<>();
        final Set<Vertex> outputs = new LinkedHashSet<>();
        Group group;
        int row;
        double mean;
        Vertex(Ref ref) { this.ref = ref; }
    }

    private static final class Group {
        final List<Vertex> members = new ArrayList<>();
        int rank;
    }

    static GraphLayout compute(Ref center, Collection<Ref> nodes, List<Edge> edges) {
        checkCancelled();
        var vertices = new TreeMap<Ref, Vertex>(Comparator.comparing((Ref r) -> r.asset().value())
                .thenComparing(r -> r.version().value()));
        for (var ref : nodes) {
            checkCancelled();
            vertices.computeIfAbsent(ref, Vertex::new);
        }
        if (vertices.isEmpty()) return new GraphLayout(Map.of(), 0, 0);
        for (var edge : edges) {
            checkCancelled();
            var input = vertices.get(edge.link().input());
            var output = vertices.get(edge.output());
            if (input != null && output != null && output.inputs.add(input)) input.outputs.add(output);
        }
        var focus = center == null ? null : vertices.get(center);
        var layers = layers(vertices.values(), focus);
        for (var layer : layers) {
            if (layer.remove(focus)) layer.add(layer.size() / 2, focus);
            numberRows(layer);
        }
        for (int pass = 0; pass < 3; pass++) {
            order(layers, true);
            order(layers.reversed(), false);
        }
        return place(layers, vertices.size());
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Graph layout cancelled");
    }

    private record Visit(Vertex vertex, Iterator<Vertex> outputs) {
        Visit(Vertex vertex) { this(vertex, vertex.outputs.iterator()); }
    }

    /** Iterative Kosaraju. A cycle in an incomplete or damaged snapshot occupies one logical layer. */
    private static List<Group> groups(Collection<Vertex> vertices) {
        var visited = new HashSet<Vertex>();
        var finished = new ArrayList<Vertex>();
        var visits = new ArrayDeque<Visit>();
        for (var root : vertices) {
            if (!visited.add(root)) continue;
            visits.push(new Visit(root));
            while (!visits.isEmpty()) {
                checkCancelled();
                var top = visits.peek();
                if (top.outputs().hasNext()) {
                    var next = top.outputs().next();
                    if (visited.add(next)) visits.push(new Visit(next));
                } else {
                    finished.add(visits.pop().vertex());
                }
            }
        }

        var result = new ArrayList<Group>();
        var stack = new ArrayDeque<Vertex>();
        for (var root : finished.reversed()) {
            if (root.group != null) continue;
            var group = new Group();
            result.add(group);
            root.group = group;
            stack.push(root);
            while (!stack.isEmpty()) {
                checkCancelled();
                var vertex = stack.pop();
                group.members.add(vertex);
                for (var input : vertex.inputs) {
                    if (input.group == null) {
                        input.group = group;
                        stack.push(input);
                    } else if (input.group != group) {
                        group.rank = Math.max(group.rank, input.group.rank + 1);
                    }
                }
            }
        }
        return result;
    }

    /** Keep longest-path ranks feasible, then pull short branches towards the selected version. */
    private static List<List<Vertex>> layers(Collection<Vertex> vertices, Vertex focus) {
        var groups = groups(vertices);
        int last = groups.stream().mapToInt(group -> group.rank).max().orElseThrow();
        int preferred = focus == null ? last / 2 : focus.group.rank;
        for (var group : groups.reversed()) {
            checkCancelled();
            int latest = last;
            for (var member : group.members) {
                for (var output : member.outputs) {
                    if (output.group != group) latest = Math.min(latest, output.group.rank - 1);
                }
            }
            group.rank = Math.clamp(preferred, group.rank, latest);
        }
        var layers = new ArrayList<List<Vertex>>();
        for (int i = 0; i <= last; i++) layers.add(new ArrayList<>());
        for (var vertex : vertices) layers.get(vertex.group.rank).add(vertex);
        return layers;
    }

    private static void numberRows(List<Vertex> layer) {
        // Twice the centered row coordinate, so the mean is independent of edge iteration order.
        for (int i = 0; i < layer.size(); i++) layer.get(i).row = 2 * i - (layer.size() - 1);
    }

    private static void order(List<List<Vertex>> layers, boolean forward) {
        for (var layer : layers) {
            checkCancelled();
            for (var vertex : layer) {
                long sum = 0;
                int count = 0;
                for (var neighbor : forward ? vertex.inputs : vertex.outputs) {
                    if (neighbor.group == vertex.group) continue;
                    sum += neighbor.row;
                    count++;
                }
                vertex.mean = count == 0 ? vertex.row : (double) sum / count;
            }
            // Stable sort preserves the preceding sweep's order for symmetric branches.
            layer.sort(Comparator.comparingDouble(vertex -> vertex.mean));
            numberRows(layer);
        }
    }

    private static GraphLayout place(List<List<Vertex>> layers, int count) {
        int rowLimit = Math.max(8, (int) Math.ceil(1.2 * Math.sqrt(count)));
        var columns = new ArrayList<List<Vertex>>();
        int tallest = 0;
        for (var layer : layers) {
            checkCancelled();
            int pieces = Math.ceilDiv(layer.size(), rowLimit);
            int first = columns.size();
            for (int i = 0; i < pieces; i++) columns.add(new ArrayList<>());
            for (int i = 0; i < layer.size(); i++) {
                var column = columns.get(first + i % pieces);
                column.add(layer.get(i));
                tallest = Math.max(tallest, column.size());
            }
        }
        var points = new LinkedHashMap<Ref, Point>();
        for (int x = 0; x < columns.size(); x++) {
            checkCancelled();
            var column = columns.get(x);
            double top = (tallest - column.size()) * (HEIGHT + GAP_Y) / 2;
            for (int y = 0; y < column.size(); y++) {
                points.put(column.get(y).ref, new Point(x * (WIDTH + GAP_X), top + y * (HEIGHT + GAP_Y)));
            }
        }
        return new GraphLayout(points, columns.size() * (WIDTH + GAP_X) - GAP_X, tallest * (HEIGHT + GAP_Y) - GAP_Y);
    }
}
