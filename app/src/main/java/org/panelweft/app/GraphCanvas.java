package org.panelweft.app;

import java.util.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.*;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.ImagePattern;
import javafx.scene.text.TextAlignment;
import javafx.util.Duration;
import org.panelweft.api.*;
import org.panelweft.core.GraphQuery;
import org.panelweft.ui.*;

import static org.panelweft.app.GraphLayout.*;

/** Logical JavaFX coordinates on a viewport-sized canvas. Never allocate a full-graph bitmap. */
final class GraphCanvas extends Region {
    private static final double DETAIL_ZOOM = .52;
    private static final int VISIBLE_PREVIEWS = 96;
    private final Canvas surface = new Canvas();
    private final BiConsumer<Ref, Boolean> select;
    private final DoubleConsumer reportZoom;
    private final Session session;
    private final ThumbnailService thumbnails;
    private final ThemeManager themes;
    private final Tooltip tip = new Tooltip();
    private final Map<Ref, Tile> tiles = new HashMap<>();
    private final ChangeListener<Theme> themeChanged = (p, previous, next) -> {
        dotTile = null;
        paint();
    };
    private Image dotTile;
    private GraphLayout layout;
    private GraphLines connections;
    private GraphQuery.Scene scene;
    private Ref selected, hovered;
    private long firstPreview, previewNanos;
    private double zoom = 1, x, y, dragX, dragY;
    private boolean moved, fitting = true, dots = true, suspended, repaintQueued;

    GraphCanvas(BiConsumer<Ref, Boolean> select, DoubleConsumer reportZoom, ThumbnailService thumbnails,
                Session session, ThemeManager themes) {
        this.select = select;
        this.reportZoom = reportZoom;
        this.thumbnails = thumbnails;
        this.session = session;
        this.themes = themes;
        themes.themeProperty().addListener(themeChanged);
        getChildren().add(surface);
        setMinSize(160, 140);
        tip.setShowDelay(Duration.millis(420));
        setCursor(Cursor.OPEN_HAND);
        setOnMouseMoved(event -> hover(hit(event.getX(), event.getY())));
        setOnMouseExited(event -> hover(null));
        setOnMousePressed(event -> {
            dragX = event.getX();
            dragY = event.getY();
            moved = false;
        });
        setOnMouseDragged(event -> {
            if (!event.isPrimaryButtonDown()) return;
            if (!moved && Math.hypot(event.getX() - dragX, event.getY() - dragY) < 3) return;
            moved = true;
            setCursor(Cursor.CLOSED_HAND);
            pan(event.getX() - dragX, event.getY() - dragY);
            dragX = event.getX();
            dragY = event.getY();
        });
        setOnMouseReleased(event -> setCursor(hovered == null ? Cursor.OPEN_HAND : Cursor.HAND));
        setOnMouseClicked(event -> {
            if (!moved && event.getButton() == MouseButton.PRIMARY)
                click(event.getX(), event.getY(), event.getClickCount() >= 2);
        });
        setOnScroll(event -> {
            zoomAt(Math.exp(Math.clamp(event.getDeltaY() * .004, -.5, .5)), event.getX(), event.getY());
            event.consume();
        });
        setOnZoom(event -> {
            zoomAt(event.getZoomFactor(), event.getX(), event.getY());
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
        suspend();
        scene = data;
        layout = geometry;
        firstPreview = previewNanos = 0;
        connections = new GraphLines(data, geometry, highlight);
        selected = focus;
        suspended = false;
        if (reset || fitting) fit();
        else paint();
    }

    void suspend() {
        suspended = true;
        forgetHover();
        tiles.values().forEach(tile -> tile.request.close());
        tiles.clear();
    }

    void clear() {
        suspend();
        scene = null;
        layout = null;
        connections = null;
        selected = null;
        fitting = true;
        surface.getGraphicsContext2D().clearRect(0, 0, surface.getWidth(), surface.getHeight());
    }

    void dispose() {
        clear();
        dotTile = null;
        themes.themeProperty().removeListener(themeChanged);
    }

    void dots(boolean enabled) { dots = enabled; paint(); }
    int retainedPreviews() { return tiles.size(); }
    int loadedImages() {
        return (int) tiles.values().stream().filter(tile -> tile.preview != null && tile.preview.image() != null).count();
    }
    long previewNanos() { return previewNanos; }
    boolean previewsReady() {
        return !suspended && !repaintQueued && scene != null && surface.getWidth() > 0
                && tiles.values().stream().allMatch(tile -> tile.preview != null);
    }

    private Ref hit(double sx, double sy) {
        return layout == null || suspended ? null : layout.hit((sx - x) / zoom, (sy - y) / zoom);
    }

    void click(double sx, double sy, boolean twice) {
        var ref = hit(sx, sy);
        if (ref != null) select.accept(ref, twice);
    }

    private void forgetHover() {
        if (hovered == null) return;
        hovered = null;
        tip.hide();
        Tooltip.uninstall(surface, tip);
        setCursor(Cursor.OPEN_HAND);
    }

    private void hover(Ref ref) {
        if (Objects.equals(hovered, ref)) return;
        forgetHover();
        if (ref != null) {
            hovered = ref;
            setCursor(Cursor.HAND);
            var node = scene.nodes().get(ref);
            var data = node.caption();
            var tile = tiles.get(ref);
            var problem = tile != null && tile.preview != null && tile.preview.image() == null
                    ? "\n" + tile.preview.message() : "";
            tip.setText(data.name() + "  V" + data.number() + "\n" + EvidenceViews.kind(data.kind())
                    + "  ·  " + state(node) + problem + (node.hasMore() ? "\n可展开相邻资产" : ""));
            Tooltip.install(surface, tip);
        }
        paint();
    }

    void selected(Ref ref) {
        if (!Objects.equals(selected, ref)) {
            selected = ref;
            paint();
        }
    }
    double scale() { return zoom; }
    double screenX(double px) { return x + px * zoom; }
    double screenY(double py) { return y + py * zoom; }

    void fit() {
        fitting = true;
        if (layout == null || layout.positions().isEmpty() || getWidth() < 90 || getHeight() < 100) return;
        forgetHover();
        zoom = Math.min(1.15, Math.min((getWidth() - 54) / layout.width(), (getHeight() - 82) / layout.height()));
        x = (getWidth() - layout.width() * zoom) / 2;
        y = (getHeight() - layout.height() * zoom) / 2;
        paint();
    }

    void center(Ref ref) {
        if (layout == null || !layout.positions().containsKey(ref)) return;
        forgetHover();
        var p = layout.positions().get(ref);
        fitting = false;
        zoom = Math.max(zoom, 1);
        x = getWidth() / 2 - p.centerX() * zoom;
        y = getHeight() / 2 - p.centerY() * zoom;
        paint();
    }

    void zoomAt(double factor, double sx, double sy) {
        if (layout == null || factor <= 0 || !Double.isFinite(factor)) return;
        forgetHover();
        fitting = false;
        double previous = zoom;
        zoom = Math.clamp(zoom * factor, .0001, 3);
        x = sx - (sx - x) * zoom / previous;
        y = sy - (sy - y) * zoom / previous;
        paint();
    }

    void pan(double dx, double dy) {
        forgetHover();
        fitting = false;
        x += dx;
        y += dy;
        paint();
    }

    private static final class Tile {
        Subscription request;
        ThumbnailService.Preview preview;
    }

    /** Drop subscriptions outside the viewport. The shared service alone owns the decoded-image cache. */
    private void syncTiles(List<Ref> visible) {
        Set<Ref> wanted = new LinkedHashSet<>();
        if (zoom >= DETAIL_ZOOM) {
            if (visible.contains(selected) && illustrated(scene.nodes().get(selected))) wanted.add(selected);
            for (var ref : visible) {
                if (wanted.size() >= VISIBLE_PREVIEWS) break;
                if (illustrated(scene.nodes().get(ref))) wanted.add(ref);
            }
        }
        tiles.entrySet().removeIf(entry -> {
            if (wanted.contains(entry.getKey())) return false;
            entry.getValue().request.close();
            return true;
        });
        for (var ref : wanted) {
            if (tiles.containsKey(ref)) continue;
            if (firstPreview == 0) firstPreview = System.nanoTime();
            var tile = new Tile();
            tiles.put(ref, tile);
            tile.request = thumbnails.request(session, ref, preview -> {
                if (tiles.get(ref) != tile || suspended) return;
                tile.preview = preview;
                if (repaintQueued) return;
                repaintQueued = true;
                Platform.runLater(() -> {
                    repaintQueued = false;
                    paint();
                });
            });
        }
    }

    private void background(GraphicsContext g, Theme theme, double width, double height) {
        g.setFill(theme.canvas);
        g.fillRect(0, 0, width, height);
        if (!dots) return;
        if (dotTile == null) {
            // A repeated two-density tile keeps high-DPI dots fine without thousands of draw calls.
            var tile = new WritableImage(34, 34);
            for (int i = 15; i <= 18; i++) for (int j = 15; j <= 18; j++) {
                double opacity = Math.clamp(2.35 - Math.hypot(i - 16.5, j - 16.5), 0, 1);
                tile.getPixelWriter().setColor(i, j, theme.dot.deriveColor(0, 1, 1, opacity));
            }
            dotTile = tile;
        }
        double step = 17 * zoom;
        while (step < 12) step *= 2;
        while (step > 24) step /= 2;
        g.setFill(new ImagePattern(dotTile, x % step, y % step, step, step, false));
        g.fillRect(0, 0, width, height);
    }

    private void paint() {
        if (suspended) return;
        double w = surface.getWidth(), h = surface.getHeight();
        if (w <= 0 || h <= 0) return;
        var theme = themes.current();
        var g = surface.getGraphicsContext2D();
        background(g, theme, w, h);
        if (scene == null) return;
        reportZoom.accept(zoom);
        double left = (-5 - x) / zoom, top = (-5 - y) / zoom;
        double right = (w + 5 - x) / zoom, bottom = (h + 5 - y) / zoom;
        var visible = new ArrayList<Ref>();
        layout.positions().forEach((ref, p) -> {
            if (p.intersects(left, top, right, bottom)) visible.add(ref);
        });
        syncTiles(visible);
        g.save();
        g.translate(x, y);
        g.scale(zoom, zoom);
        connections.paint(g, theme, selected, hovered, zoom, left, top, right, bottom);
        for (var ref : visible) card(g, theme, layout.positions().get(ref), scene.nodes().get(ref));
        g.restore();
        if (firstPreview != 0 && previewNanos == 0 && previewsReady()) previewNanos = System.nanoTime() - firstPreview;
    }

    static String state(GraphQuery.Node node) {
        var parts = new ArrayList<String>();
        parts.add(node.caption().active() ? "启用" : "停用");
        parts.add(node.caption().current() ? "当前版本" : "历史版本");
        if (node.direct()) parts.add("直接影响");
        if (node.indirect()) parts.add("间接影响");
        if (node.reviewed()) parts.add("已复核（保留）");
        return String.join(" · ", parts);
    }

    static String truncate(String text, int length) {
        if (text.codePointCount(0, text.length()) <= length) return text;
        return text.substring(0, text.offsetByCodePoints(0, length - 1)) + "…";
    }

    private void card(GraphicsContext g, Theme theme, Point p, GraphQuery.Node node) {
        var data = node.caption();
        boolean chosen = data.ref().equals(selected), over = data.ref().equals(hovered);
        boolean dim = connections.dim(data.ref()) && !chosen && !over;
        Color background = chosen ? theme.paper.interpolate(theme.selected, .32) : over ? theme.hover : theme.paper;
        Color border = !data.active() ? theme.danger : over ? theme.accent : theme.line;
        Color ink = dim ? theme.muted : theme.ink;
        g.save();
        g.translate(p.x(), p.y());
        if (chosen) {
            g.setStroke(theme.accent);
            g.setLineWidth(2 / Math.max(.2, zoom));
            g.strokeRoundRect(-3.5, -3.5, p.width() + 7, p.height() + 7, 17, 17);
        }
        g.setFill(background);
        g.fillRoundRect(0, 0, p.width(), p.height(), 11, 11);
        if (zoom < DETAIL_ZOOM) {
            simplified(g, node, p, ink, theme);
        } else {
            double offset = 0;
            if (illustrated(node)) {
                preview(g, theme, p, node);
                offset = PREVIEW;
            }
            g.translate(0, offset);
            g.setTextBaseline(VPos.CENTER);
            Icon.kind(data.kind()).draw(g, 10, 9, 16, ink);
            g.setFont(Typography.font(13.5, true));
            g.setFill(ink);
            String version = "V" + data.number();
            double room = p.width() - 50 - Math.max(20, version.length() * 7);
            g.fillText(truncate(data.name(), Math.max(4, (int) (room / 13.5))), 32, 17, room);
            g.setTextAlign(TextAlignment.RIGHT);
            g.setFill(theme.muted);
            g.setFont(Typography.font(11.5, false));
            g.fillText(version, p.width() - 11, 17, Math.max(20, version.length() * 7));
            g.setTextAlign(TextAlignment.LEFT);
            metadata(g, node, theme, p.width());
            g.translate(0, -offset);
        }
        if (dim) {
            g.setFill(theme.canvas.deriveColor(0, 1, 1, .23));
            g.fillRoundRect(0, 0, p.width(), p.height(), 11, 11);
        }
        if (!data.active()) g.setLineDashes(5, 3);
        g.setStroke(border);
        g.setLineWidth((over ? 1.4 : 1) / Math.max(.65, zoom));
        g.strokeRoundRect(0, 0, p.width(), p.height(), 11, 11);
        g.restore();
    }

    private void simplified(GraphicsContext g, GraphQuery.Node node, Point p, Color ink, Theme theme) {
        var data = node.caption();
        var tone = !data.active() ? theme.danger : !data.current() || node.direct() || node.indirect()
                ? theme.warning : node.reviewed() ? theme.success : ink;
        double middle = p.height() / 2;
        if (zoom < .24) {
            Icon.kind(data.kind()).draw(g, p.width() / 2 - 19, middle - 19, 38, tone);
        } else {
            Icon.kind(data.kind()).draw(g, 9, middle - 13, 26, tone);
            g.setFill(ink);
            g.setTextBaseline(VPos.CENTER);
            g.setFont(Typography.font(19, true));
            g.fillText(truncate(data.name(), 6), 42, middle, p.width() - 52);
        }
    }

    private void metadata(GraphicsContext g, GraphQuery.Node node, Theme theme, double width) {
        var data = node.caption();
        var facts = new ArrayList<String>();
        if (!data.current()) {
            var number = connections.current(data.ref());
            facts.add(number == null ? "历史版本" : "已更新至 V" + number);
        }
        if (!data.active()) facts.add("停用");
        if (node.direct()) facts.add("直接影响");
        if (node.indirect()) facts.add("间接影响");
        if (node.reviewed()) facts.add("已复核");
        Color tone = !data.active() ? theme.danger : !data.current() || node.direct() || node.indirect()
                ? theme.warning : theme.muted;
        g.setFill(tone);
        g.setFont(Typography.font(12, false));
        g.fillText(EvidenceViews.kind(data.kind()), 11, 41);
        g.fillText(facts.isEmpty() ? "当前版本" : facts.removeFirst(), 45, 41, width - 68);
        if (!facts.isEmpty()) g.fillText(String.join(" · ", facts), 11, 59, width - 22);
        if (node.hasMore()) Icon.PLUS.draw(g, width - 22, 34, 14, theme.muted);
    }

    private void preview(GraphicsContext g, Theme theme, Point p, GraphQuery.Node node) {
        var tile = tiles.get(node.caption().ref());
        var preview = tile == null ? null : tile.preview;
        double width = p.width();
        g.save();
        g.beginPath();
        g.moveTo(0, PREVIEW);
        g.lineTo(0, 6);
        g.quadraticCurveTo(0, 0, 6, 0);
        g.lineTo(width - 6, 0);
        g.quadraticCurveTo(width, 0, width, 6);
        g.lineTo(width, PREVIEW);
        g.closePath();
        g.clip();
        g.setFill(theme.panel);
        g.fillRect(0, 0, width, PREVIEW);
        if (preview == null || preview.image() == null) {
            Color tone = preview == null ? theme.muted : preview.busy() ? theme.warning : theme.danger;
            Icon.kind(node.caption().kind()).draw(g, width / 2 - 12, 19, 24, tone);
            g.setFill(tone);
            g.setFont(Typography.font(11.5, false));
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(preview == null ? "正在加载" : preview.message(), width / 2, 60, width - 12);
        } else {
            Image image = preview.image();
            double sx = width / image.getWidth(), sy = PREVIEW / image.getHeight();
            double scale = node.caption().kind() == Kind.PAGE || Math.max(sx, sy) > 1.18 * Math.min(sx, sy)
                    ? Math.min(sx, sy) : Math.max(sx, sy);
            double w = image.getWidth() * scale, h = image.getHeight() * scale;
            g.drawImage(image, (width - w) / 2, (PREVIEW - h) / 2, w, h);
        }
        g.restore();
    }
}
