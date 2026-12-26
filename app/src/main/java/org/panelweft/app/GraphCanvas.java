package org.panelweft.app;

import java.util.*;
import java.util.function.*;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.*;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.*;
import org.panelweft.api.*;
import org.panelweft.core.GraphQuery;

import static org.panelweft.app.GraphLayout.*;

/** A viewport-sized surface, even when the layout is much larger than the screen. */
final class GraphCanvas extends Region {
    private final Canvas surface = new Canvas();
    private final BiConsumer<Ref, Boolean> select;
    private final DoubleConsumer reportZoom;
    private GraphLayout layout;
    private GraphQuery.Scene scene;
    private Set<Edge> highlighted = Set.of();
    private Ref selected;
    private double zoom = 1, x, y, dragX, dragY;
    private boolean moved, fitting = true;

    GraphCanvas(BiConsumer<Ref, Boolean> select, DoubleConsumer reportZoom) {
        this.select = select;
        this.reportZoom = reportZoom;
        getChildren().add(surface);
        setMinSize(160, 140);
        setCursor(Cursor.OPEN_HAND);
        setOnMousePressed(event -> {
            dragX = event.getX();
            dragY = event.getY();
            moved = false;
        });
        setOnMouseDragged(event -> {
            if (!event.isPrimaryButtonDown()) return;
            moved = true;
            setCursor(Cursor.CLOSED_HAND);
            pan(event.getX() - dragX, event.getY() - dragY);
            dragX = event.getX();
            dragY = event.getY();
        });
        setOnMouseReleased(event -> setCursor(Cursor.OPEN_HAND));
        setOnMouseClicked(event -> {
            if (moved || event.getButton() != MouseButton.PRIMARY) return;
            click(event.getX(), event.getY(), event.getClickCount() >= 2);
        });
        setOnScroll(event -> {
            zoomAt(Math.exp(Math.clamp(event.getDeltaY() * 0.004, -0.5, 0.5)), event.getX(), event.getY());
            event.consume();
        });
    }

    @Override protected void layoutChildren() {
        surface.setWidth(getWidth());
        surface.setHeight(getHeight());
        if (fitting && layout != null) fit();
        else paint();
    }

    void display(GraphQuery.Scene data, GraphLayout geometry, Ref focus, Set<Edge> highlight, boolean reset) {
        scene = data;
        layout = geometry;
        highlighted = highlight;
        selected = focus;
        if (reset || fitting) fit();
        else paint();
    }

    void clear() {
        scene = null;
        layout = null;
        highlighted = Set.of();
        selected = null;
        paint();
    }

    void click(double sx, double sy, boolean twice) {
        if (layout == null) return;
        double px = (sx - x) / zoom, py = (sy - y) / zoom;
        for (var row : layout.positions().entrySet()) {
            var p = row.getValue();
            if (px >= p.x() && px <= p.x() + WIDTH && py >= p.y() && py <= p.y() + HEIGHT) {
                select.accept(row.getKey(), twice);
                return;
            }
        }
    }

    void selected(Ref ref) { selected = ref; paint(); }
    double scale() { return zoom; }
    double screenX(double px) { return x + px * zoom; }
    double screenY(double py) { return y + py * zoom; }

    void fit() {
        if (layout == null || getWidth() < 40 || getHeight() < 40) return;
        fitting = true;
        zoom = Math.min(1.32, Math.min((getWidth() - 54) / layout.width(), (getHeight() - 54) / layout.height()));
        zoom = Math.max(0.001, zoom);
        x = (getWidth() - layout.width() * zoom) / 2;
        y = (getHeight() - layout.height() * zoom) / 2;
        paint();
    }

    void center(Ref ref) {
        if (layout == null || !layout.positions().containsKey(ref)) return;
        var p = layout.positions().get(ref);
        fitting = false;
        zoom = Math.max(zoom, 1);
        x = getWidth() / 2 - (p.x() + WIDTH / 2) * zoom;
        y = getHeight() / 2 - (p.y() + HEIGHT / 2) * zoom;
        paint();
    }

    void zoomAt(double factor, double sx, double sy) {
        if (layout == null) return;
        fitting = false;
        double previous = zoom;
        zoom = Math.clamp(zoom * factor, 0.001, 3);
        x = sx - (sx - x) * zoom / previous;
        y = sy - (sy - y) * zoom / previous;
        paint();
    }

    void pan(double dx, double dy) {
        fitting = false;
        x += dx;
        y += dy;
        paint();
    }

    private void paint() {
        double w = surface.getWidth(), h = surface.getHeight();
        var g = surface.getGraphicsContext2D();
        g.setFill(Color.web("#f2f6f7"));
        g.fillRect(0, 0, w, h);
        if (scene == null) return;
        reportZoom.accept(zoom);
        g.setFill(Color.web("#d9e2e5"));
        for (double px = x % 22; px < w; px += 22) {
            for (double py = y % 22; py < h; py += 22) g.fillOval(px, py, 1.5, 1.5);
        }
        g.save();
        g.translate(x, y);
        g.scale(zoom, zoom);
        for (var edge : scene.edges()) if (!highlighted.contains(edge)) line(g, edge, false);
        for (var edge : scene.edges()) if (highlighted.contains(edge)) line(g, edge, true);
        for (var item : layout.positions().entrySet()) {
            var point = item.getValue();
            if (screenX(point.x() + WIDTH) < 0 || screenX(point.x()) > w
                    || screenY(point.y() + HEIGHT) < 0 || screenY(point.y()) > h) continue;
            card(g, point, scene.nodes().get(item.getKey()));
        }
        g.restore();
    }

    private void line(GraphicsContext g, Edge edge, boolean hot) {
        var from = layout.positions().get(edge.link().input());
        var to = layout.positions().get(edge.output());
        if (from == null || to == null) return;
        boolean related = edge.link().input().equals(selected) || edge.output().equals(selected);
        boolean disabled = !scene.nodes().get(edge.link().input()).caption().active();
        boolean old = !edge.link().input().equals(edge.currentInput());
        var ink = Color.web(hot ? "#ce630a" : disabled ? "#aa4650" : old ? "#b18b4a" :
                related && highlighted.isEmpty() ? "#228d84" : "#99aeb7");
        double start = from.x() + WIDTH, finish = to.x();
        double y1 = from.y() + HEIGHT / 2, y2 = to.y() + HEIGHT / 2;
        double bend = Math.max(22, (finish - start) * .5);
        g.setGlobalAlpha(hot || related || disabled ? 1 : scene.edges().size() > 80 ? 0.38 : 0.78);
        g.setStroke(ink);
        g.setFill(ink);
        g.setLineWidth((hot ? 3.3 : related ? 2.1 : 1.45) / Math.max(.35, zoom));
        if (!hot && (old || disabled)) g.setLineDashes(6, 4);
        g.beginPath();
        g.moveTo(start, y1);
        g.bezierCurveTo(start + bend, y1, finish - bend, y2, finish, y2);
        g.stroke();
        g.setLineDashes();
        g.fillPolygon(new double[]{finish - 8, finish, finish - 8}, new double[]{y2 - 4, y2, y2 + 4}, 3);
        g.setGlobalAlpha(1);
        if (zoom >= .8 && scene.edges().size() <= 16 && (hot || related)) {
            var position = EvidenceViews.position(edge.link().position());
            if (position.length() <= 6 && Math.abs(finish - start) < 105) {
                double mid = (start + finish) / 2, top = (y1 + y2) / 2;
                double size = Math.min(72, position.length() * 11 + 12);
                g.setFill(Color.web(hot ? "#fff0da" : "#f2f6f7"));
                g.fillRoundRect(mid - size / 2, top - 10, size, 20, 8, 8);
                g.setTextAlign(TextAlignment.CENTER);
                g.setTextBaseline(VPos.CENTER);
                g.setFont(Font.font(11));
                g.setFill(ink);
                g.fillText(position, mid, top, size - 4);
                g.setTextAlign(TextAlignment.LEFT);
            }
        }
    }

    static String state(GraphQuery.Node node) {
        var parts = new ArrayList<String>();
        parts.add(node.caption().active() ? "● 启用" : "× 停用");
        if (!node.caption().current()) parts.add("◇ 旧版");
        if (node.direct()) parts.add("! 直接");
        if (node.indirect()) parts.add("↳ 间接");
        if (node.reviewed()) parts.add("✓ 已复核");
        return String.join("  ", parts);
    }

    private void card(GraphicsContext g, Point p, GraphQuery.Node node) {
        var data = node.caption();
        boolean chosen = data.ref().equals(selected);
        String accent = !data.active() ? "#af354b" : !data.current() ? "#a85708" :
                node.direct() ? "#ad5310" : node.indirect() ? "#6952a0" : "#14786b";
        g.save();
        g.translate(p.x(), p.y());
        g.setFill(Color.web("#294b5c", 0.09));
        g.fillRoundRect(0, 3, WIDTH, HEIGHT, 15, 15);
        g.setFill(Color.web(chosen ? "#164e51" : !data.active() ? "#fff5f6" : "#ffffff"));
        g.fillRoundRect(0, 0, WIDTH, HEIGHT, 15, 15);
        if (!data.active()) g.setLineDashes(6, 3);
        g.setStroke(Color.web(chosen ? "#0c383f" : !data.active() ? accent : "#b9cbd1"));
        g.setLineWidth(chosen ? 2.5 : 1.1);
        g.strokeRoundRect(0, 0, WIDTH, HEIGHT, 15, 15);
        g.setLineDashes();
        g.setFill(Color.web(chosen ? "#70dfbd" : accent));
        g.fillRoundRect(0, 16, 4, HEIGHT - 32, 4, 4);
        if (zoom >= .28) {
            g.setTextBaseline(VPos.CENTER);
            g.setFill(Color.web(chosen ? "#ccede8" : "#526b79"));
            g.setFont(Font.font(12));
            g.fillText(EvidenceViews.kind(data.kind()) + "    ·    V" + data.number()
                    + (data.current() ? "  当前" : "  历史"), 14, 18, WIDTH - 42);
            g.setFont(Font.font("System", FontWeight.BOLD, 16));
            g.setFill(Color.web(chosen ? "#ffffff" : "#18353d"));
            g.fillText(data.name(), 14, 42, WIDTH - 26);
            g.setFont(Font.font("System", FontWeight.MEDIUM, 12));
            g.setFill(Color.web(chosen ? "#a3f2d4" : accent));
            g.fillText(state(node), 14, 68, WIDTH - 24);
            if (node.hasMore()) {
                g.setFont(Font.font(17));
                g.fillText("+", WIDTH - 23, 17);
            }
        }
        g.restore();
    }
}
