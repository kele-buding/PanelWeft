package org.panelweft.app;

import org.panelweft.api.Edge;
import org.panelweft.api.Ref;
import org.panelweft.api.Use;
import org.panelweft.core.GraphQuery;

import java.util.*;
import java.util.concurrent.CancellationException;

/** Geometry only. The view keeps the original edges, including distinct uses of the same version. */
record GraphLayout(Map<Ref, Point> positions, double width, double height, Map<Pair, Double> lanes) {
    static final double WIDTH = 184, HEIGHT = 64, GAP_X = 102, GAP_Y = 24;
    static final double PREVIEW = 56, EXTRA_LINE = 22;

    record Point(double x, double y, double width, double height) {
        Point(double x, double y) { this(x, y, WIDTH, HEIGHT); }
        double right() { return x + width; }
        double bottom() { return y + height; }
        double centerX() { return x + width / 2; }
        double centerY() { return y + height / 2; }
        boolean contains(double px, double py) {
            return px >= x && px <= right() && py >= y && py <= bottom();
        }
        boolean intersects(double left, double top, double right, double bottom) {
            return x <= right && y <= bottom && right() >= left && bottom() >= top;
        }
    }

    record Viewport(double scale, double x, double y) {}

    /** Reserve the bottom controls. When the graph would be illegible, show the centre and
     * as much adjacent content as possible without panning past the end of a short branch. */
    Viewport viewport(double screenWidth, double screenHeight, Ref center, boolean automatic) {
        double w = Math.max(1, screenWidth - 44), h = Math.max(1, screenHeight - 74);
        double scale = Math.min(1.15, Math.min(w / width, h / height));
        if (automatic) scale = Math.max(.85, scale);
        var point = positions.get(center);
        double x = offset(w, width * scale, point.centerX() * scale);
        double y = offset(h, height * scale, point.centerY() * scale);
        return new Viewport(scale, x + 22, y + 18);
    }

    private static double offset(double available, double content, double focus) {
        if (content <= available) return (available - content) / 2;
        return Math.clamp(available / 2 - focus, available - content, 0);
    }

    record Pair(Ref input, Ref output) {
        Pair(Edge edge) { this(edge.link().input(), edge.output()); }
    }

    GraphLayout(Map<Ref, Point> positions, double width, double height) {
        this(positions, width, height, Map.of());
    }

    GraphLayout {
        positions = Collections.unmodifiableMap(new LinkedHashMap<>(positions));
        lanes = Map.copyOf(lanes);
    }

    static boolean illustrated(GraphQuery.Node node) {
        return switch (node.caption().kind()) {
            case FRAME, IMAGE, PAGE -> true;
            default -> false;
        };
    }

    static double height(GraphQuery.Node node) {
        if (node == null) return HEIGHT;
        int facts = GraphStatus.markers(node).size();
        return HEIGHT + (illustrated(node) ? PREVIEW : 0) + (facts > 1 ? EXTRA_LINE : 0);
    }

    Ref hit(double x, double y) {
        for (var entry : positions.entrySet()) {
            if (entry.getValue().contains(x, y)) return entry.getKey();
        }
        return null;
    }

    private static final class Vertex {
        final Ref ref;
        final Set<Vertex> inputs = new LinkedHashSet<>();
        final Set<Vertex> outputs = new LinkedHashSet<>();
        Group group;
        int row, panel;
        double mean;
        double height;
        Vertex(Ref ref) { this.ref = ref; }
    }

    private static final class Group {
        final List<Vertex> members = new ArrayList<>();
        int rank;
    }

    static GraphLayout compute(Ref center, Map<Ref, GraphQuery.Node> nodes, List<Edge> edges) {
        return compute(center, nodes.keySet(), nodes, edges);
    }

    static GraphLayout compute(Ref center, Collection<Ref> nodes, List<Edge> edges) {
        return compute(center, nodes, Map.of(), edges);
    }

    private static GraphLayout compute(Ref center, Collection<Ref> nodes, Map<Ref, GraphQuery.Node> details,
                                       List<Edge> edges) {
        checkCancelled();
        var vertices = new TreeMap<Ref, Vertex>(Comparator.comparing((Ref r) -> r.asset().value())
                .thenComparing(r -> r.version().value()));
        for (var ref : nodes) {
            checkCancelled();
            vertices.computeIfAbsent(ref, Vertex::new).height = height(details.get(ref));
        }
        if (vertices.isEmpty()) return new GraphLayout(Map.of(), 0, 0);
        for (var edge : edges) {
            checkCancelled();
            var input = vertices.get(edge.link().input());
            var output = vertices.get(edge.output());
            if (input == null || output == null) continue;
            if (output.inputs.add(input)) input.outputs.add(output);
            if (edge.link().use() == Use.PANEL) {
                if (edge.link().position().equals("TOP")) input.panel--;
                if (edge.link().position().equals("BOTTOM")) input.panel++;
            }
        }
        var focus = center == null ? null : vertices.get(center);
        var layers = layers(vertices.values(), focus);
        for (var layer : layers) {
            if (layer.remove(focus)) layer.add(layer.size() / 2, focus);
            layer.sort(Comparator.comparingInt(v -> v.panel));
            numberRows(layer);
        }
        for (int pass = 0; pass < 3; pass++) {
            order(layers, true);
            order(layers.reversed(), false);
        }
        return place(layers, vertices.size(), !details.isEmpty());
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
            layer.sort(Comparator.comparingDouble((Vertex v) -> v.mean).thenComparingInt(v -> v.panel));
            numberRows(layer);
        }
    }

    private static GraphLayout place(List<List<Vertex>> layers, int count, boolean illustrated) {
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
        double required = 0;
        for (var column : columns) required = Math.max(required, columnHeight(column, GAP_Y));
        // On small diagrams spread the short text nodes alongside their taller neighbours.
        if (illustrated && count <= 12) required += Math.min(60, (tallest - 1) * 30);
        var points = new LinkedHashMap<Ref, Point>();
        for (int x = 0; x < columns.size(); x++) {
            checkCancelled();
            var column = columns.get(x);
            double gap = column.size() < 2 ? 0 : (required - columnHeight(column, 0)) / (column.size() - 1);
            if (illustrated) {
                double maximum = column.stream().anyMatch(v -> v.height >= HEIGHT + PREVIEW) ? 56 : 100;
                gap = Math.min(maximum, gap);
            }
            double top = (required - columnHeight(column, gap)) / 2;
            for (var vertex : column) {
                points.put(vertex.ref, new Point(x * (WIDTH + GAP_X), top, WIDTH, vertex.height));
                top += vertex.height + gap;
            }
        }
        var lanes = new HashMap<Pair, Double>();
        var bySpan = new HashMap<Span, List<Band>>();
        for (var column : columns) for (var from : column) {
            checkCancelled();
            var source = points.get(from.ref);
            for (var to : from.outputs) {
                var target = points.get(to.ref);
                if (target.x() == source.right() + GAP_X) continue;
                var span = new Span(source.x(), target.x());
                var bands = bySpan.computeIfAbsent(span, s -> s.blocked(points.values()));
                double middle = (source.centerY() + target.centerY()) / 2;
                for (var band : bands) {
                    if (middle < band.top) break;
                    if (middle <= band.bottom) {
                        middle = middle - band.top < band.bottom - middle ? band.top : band.bottom;
                        break;
                    }
                }
                lanes.put(new Pair(from.ref, to.ref), middle);
            }
        }
        return new GraphLayout(points, columns.size() * (WIDTH + GAP_X) - GAP_X, required, lanes);
    }

    private static double columnHeight(List<Vertex> column, double gap) {
        return column.stream().mapToDouble(v -> v.height).sum() + (column.size() - 1) * gap;
    }

    private record Band(double top, double bottom) {}

    /** A skipped column needs a free horizontal corridor. Merge its occupied intervals once per span. */
    private record Span(double from, double to) {
        List<Band> blocked(Collection<Point> points) {
            var bands = new ArrayList<Band>();
            for (var point : points) {
                boolean crosses = from < to ? from < point.x() && point.x() < to
                        : to <= point.x() && point.x() <= from;
                if (crosses) bands.add(new Band(point.y() - 10, point.bottom() + 10));
            }
            bands.sort(Comparator.comparingDouble(Band::top));
            var merged = new ArrayList<Band>();
            for (var band : bands) {
                if (!merged.isEmpty() && merged.getLast().bottom > band.top) {
                    var previous = merged.removeLast();
                    merged.add(new Band(previous.top, Math.max(previous.bottom, band.bottom)));
                } else merged.add(band);
            }
            return merged;
        }
    }
}
