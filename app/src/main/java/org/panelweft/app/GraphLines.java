package org.panelweft.app;

import java.util.*;
import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.text.TextAlignment;
import org.panelweft.api.Edge;
import org.panelweft.api.Ref;
import org.panelweft.core.GraphQuery;
import org.panelweft.ui.Theme;
import org.panelweft.ui.Typography;

import static org.panelweft.app.GraphLayout.*;

/** Visual aggregation only. The inspector still receives every original position. */
final class GraphLines {
    private record Wire(Pair pair, Point from, Point to, Double lane, String label, boolean hot,
                        boolean disabled, boolean old) {}
    private final List<Wire> wires = new ArrayList<>();
    private final Set<Ref> emphasized = new HashSet<>();
    private final Map<Pair, Double> ports = new HashMap<>();
    private final Map<Ref, Long> current = new HashMap<>();

    GraphLines(GraphQuery.Scene scene, GraphLayout layout, Set<Edge> marked) {
        var groups = new LinkedHashMap<Pair, List<Edge>>();
        for (var edge : scene.edges()) {
            var pair = new Pair(edge);
            groups.computeIfAbsent(pair, ignored -> new ArrayList<>()).add(edge);
            if (edge.currentNumber() != null) current.put(pair.input(), edge.currentNumber());
        }
        groups.forEach((pair, edges) -> {
            var from = layout.positions().get(pair.input());
            var to = layout.positions().get(pair.output());
            if (from == null || to == null) return;
            boolean hot = !marked.isEmpty() && edges.stream().anyMatch(marked::contains);
            if (hot) {
                emphasized.add(pair.input());
                emphasized.add(pair.output());
            }
            var first = edges.getFirst();
            var label = EvidenceViews.position(first.link().position());
            if (edges.size() == 2 && label.length() + edges.getLast().link().position().length() <= 9) {
                label += " · " + EvidenceViews.position(edges.getLast().link().position());
            } else if (edges.size() > 1) {
                label = "共 " + edges.size() + " 处";
            }
            wires.add(new Wire(pair, from, to, layout.lanes().get(pair), label, hot,
                    !scene.nodes().get(pair.input()).caption().active(), !pair.input().equals(first.currentInput())));
        });

        var incoming = new HashMap<Ref, List<Wire>>();
        for (var wire : wires) incoming.computeIfAbsent(wire.pair.output(), k -> new ArrayList<>()).add(wire);
        for (var group : incoming.values()) {
            if (group.size() < 2) continue;
            group.sort(Comparator.comparingDouble(w -> w.lane == null ? w.from.centerY() : w.lane));
            var target = group.getFirst().to;
            double step = Math.min(24, (target.height() - 24) / (group.size() - 1));
            for (int i = 0; i < group.size(); i++) {
                var wire = group.get(i);
                ports.put(wire.pair, target.centerY() + step * (i - (group.size() - 1) / 2.0));
            }
        }
    }

    private double port(Wire wire) { return ports.getOrDefault(wire.pair, wire.to.centerY()); }

    boolean dim(Ref ref) { return !emphasized.isEmpty() && !emphasized.contains(ref); }
    Long current(Ref ref) { return current.get(ref); }

    void paint(GraphicsContext g, Theme theme, Ref selected, Ref hovered, double zoom,
               double left, double top, double right, double bottom) {
        var labels = new ArrayList<Wire>();
        for (int pass = 0; pass < 2; pass++) {
            for (var wire : wires) {
                boolean strong = strong(wire, selected, hovered);
                if (strong != (pass == 1)) continue;
                var a = wire.from;
                var b = wire.to;
                if (Math.min(a.x(), b.x()) - 36 > right || Math.max(a.right(), b.right()) + 36 < left) continue;
                if (wire.lane == null && (Math.max(a.centerY(), port(wire)) < top
                        || Math.min(a.centerY(), port(wire)) > bottom)) continue;
                stroke(g, theme, wire, strong, zoom);
                if (wire.lane == null && zoom >= .6 && (strong || wires.size() <= 18)) labels.add(wire);
            }
        }
        g.setGlobalAlpha(1);
        if (labels.isEmpty()) return;
        g.setTextAlign(TextAlignment.CENTER);
        g.setTextBaseline(VPos.CENTER);
        g.setFont(Typography.font(11.5, false));
        var placed = new HashMap<Double, List<Double>>();
        for (var wire : labels.reversed()) {
            double x = (wire.from.right() + wire.to.x()) / 2;
            double y = (wire.from.centerY() + port(wire)) / 2;
            var occupied = placed.computeIfAbsent(x, ignored -> new ArrayList<>());
            if (occupied.stream().anyMatch(used -> Math.abs(used - y) < 18)) continue;
            occupied.add(y);
            String text = GraphCanvas.truncate(wire.label, 8);
            double width = Math.min(GAP_X - 16, 10 + text.length() * 11.5);
            g.setFill(theme.canvas);
            g.fillRoundRect(x - width / 2, y - 8, width, 16, 4, 4);
            g.setFill(wire.disabled ? theme.danger : wire.hot ? theme.warning
                    : strong(wire, selected, hovered) ? theme.accent : theme.muted);
            g.fillText(text, x, y, width - 6);
        }
        g.setTextAlign(TextAlignment.LEFT);
    }

    private boolean strong(Wire wire, Ref selected, Ref hovered) {
        if (!emphasized.isEmpty()) return wire.hot;
        return wire.pair.input().equals(selected) || wire.pair.output().equals(selected)
                || wire.pair.input().equals(hovered) || wire.pair.output().equals(hovered);
    }

    private void stroke(GraphicsContext g, Theme theme, Wire wire, boolean strong, double zoom) {
        var ink = wire.disabled ? theme.danger : wire.hot ? theme.warning : strong ? theme.accent
                : wire.old ? theme.warning : theme.edge;
        g.setGlobalAlpha(strong ? 1 : wires.size() > 80 ? .34 : emphasized.isEmpty() ? .84 : .56);
        g.setStroke(ink);
        g.setFill(ink);
        g.setLineWidth((wire.hot ? 1.95 : strong ? 1.65 : 1.1) / Math.max(.38, zoom));
        if (!wire.hot && (wire.disabled || wire.old)) g.setLineDashes(5, 4);
        double x1 = wire.from.right(), x2 = wire.to.x();
        double y1 = wire.from.centerY(), y2 = port(wire);
        g.beginPath();
        g.moveTo(x1, y1);
        if (wire.lane == null) {
            double middle = (x1 + x2) / 2;
            g.bezierCurveTo(middle, y1, middle, y2, x2, y2);
        } else {
            double lane = wire.lane;
            g.bezierCurveTo(x1 + 25, y1, x1 + 25, lane, x1 + 42, lane);
            g.lineTo(x2 - 42, lane);
            g.bezierCurveTo(x2 - 25, lane, x2 - 25, y2, x2, y2);
        }
        g.stroke();
        g.setLineDashes();
        // Leave room for the selection ring, which is painted after the line.
        double size = 9.5 / Math.clamp(zoom, .52, 1.35);
        x2 -= 4.8;
        g.beginPath();
        g.moveTo(x2, y2);
        g.lineTo(x2 - size, y2 - size / 2);
        g.lineTo(x2 - size, y2 + size / 2);
        g.closePath();
        g.fill();
    }
}
