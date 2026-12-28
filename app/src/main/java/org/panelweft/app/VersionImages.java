package org.panelweft.app;

import java.util.ArrayList;
import java.util.List;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** Shared normalized viewport. A thumbnail is never represented as the original file. */
final class VersionImages extends VBox implements AutoCloseable {
    private final List<Subscription> subscriptions = new ArrayList<>();
    private final Label scale = Ui.label("", "muted");
    private final List<Viewport> views = new ArrayList<>();
    private double zoom = 1, x, y;

    VersionImages(CompareTab owner, Diff diff) {
        var pair = new HBox(1);
        pair.getStyleClass().add("image-pair");
        for (var detail : List.of(diff.left(), diff.right())) {
            var view = new Viewport();
            views.add(view);
            var info = Ui.label("", "muted");
            info.setMinWidth(0);
            var side = new VBox(4, view, info);
            side.getStyleClass().add("image-side");
            side.setMinSize(0, 0);
            side.setAlignment(Pos.CENTER);
            side.setPrefWidth(1);
            VBox.setVgrow(view, Priority.ALWAYS);
            HBox.setHgrow(side, Priority.ALWAYS);
            pair.getChildren().add(side);
            String prefix = "V" + detail.info().versionNumber() + "  ·  ";
            if (detail.content() instanceof PageLayout page) info.setText(prefix + VersionDiff.layout(page));
            else info.setText(prefix + "正读取原件信息…");
            subscriptions.add(owner.host.thumbnails().request(owner.session, detail.info().ref(), preview -> {
                if (preview.image() == null) {
                    var access = detail.info().content();
                    var reason = switch (access) {
                        case MISSING, DENIED, CORRUPT -> "原件" + VersionTab.access(access);
                        default -> preview.message();
                    };
                    info.setText(prefix + reason);
                    view.error(preview.busy() ? "稍后刷新重试" : "请核实原件后刷新");
                    return;
                }
                if (detail.content() instanceof ImageContent image) {
                    var metadata = owner.host.thumbnails().originalInfo(owner.session, image.resource());
                    if (metadata.isEmpty()) info.setText(prefix + "刷新以查看原件信息");
                    else {
                        var data = metadata.get();
                        int gcd = gcd(data.width(), data.height());
                        info.setText(prefix + data.width() + " × " + data.height() + "  ·  "
                                + data.width() / gcd + "∶" + data.height() / gcd + "  ·  " + data.format());
                    }
                }
                view.image.setImage(preview.image());
                view.message.setVisible(false);
                view.requestLayout();
            }));
        }
        var toolbar = Ui.toolbar(Ui.label("同步预览", "muted"), Ui.icon(Icon.MINUS, "缩小", () -> zoom(1 / 1.25)),
                scale, Ui.icon(Icon.PLUS, "放大", () -> zoom(1.25)),
                Ui.icon(Icon.FIT, "适应窗口", () -> { x = y = 0; zoom(1 / zoom); }),
                Ui.label("拖动任一侧平移", "muted"));
        VBox.setVgrow(pair, Priority.ALWAYS);
        getChildren().addAll(pair, toolbar);
        setMinHeight(140);
        zoom(1);
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int remainder = a % b;
            a = b;
            b = remainder;
        }
        return a;
    }

    private void zoom(double factor) {
        zoom = Math.clamp(zoom * factor, 1, 8);
        scale.setText(Math.round(zoom * 100) + "%");
        move(x, y);
    }

    private void move(double nx, double ny) {
        double bound = (zoom - 1) / 2;
        x = Math.clamp(nx, -bound, bound);
        y = Math.clamp(ny, -bound, bound);
        views.forEach(Viewport::requestLayout);
    }

    private final class Viewport extends StackPane {
        private final ImageView image = new ImageView();
        private final Label message = Ui.label("正在读取图片…", "muted");
        private double startX, startY;

        Viewport() {
            setMinSize(0, 0);
            image.setManaged(false);
            image.setPreserveRatio(true);
            image.setSmooth(true);
            var bounds = new Rectangle();
            bounds.widthProperty().bind(widthProperty());
            bounds.heightProperty().bind(heightProperty());
            setClip(bounds);
            getChildren().addAll(image, message);
            setOnMousePressed(e -> {
                startX = e.getX() - x * getWidth();
                startY = e.getY() - y * getHeight();
            });
            setOnMouseDragged(e -> move((e.getX() - startX) / Math.max(1, getWidth()),
                    (e.getY() - startY) / Math.max(1, getHeight())));
            setOnScroll(e -> { zoom(e.getDeltaY() > 0 ? 1.1 : 1 / 1.1); e.consume(); });
        }

        void error(String reason) {
            image.setImage(null);
            message.setVisible(true);
            message.setWrapText(true);
            message.setText(reason);
        }

        @Override protected void layoutChildren() {
            super.layoutChildren();
            image.setFitWidth(getWidth() * zoom);
            image.setFitHeight(getHeight() * zoom);
            var b = image.getLayoutBounds();
            double dx = Math.max(0, (b.getWidth() - getWidth()) / 2);
            double dy = Math.max(0, (b.getHeight() - getHeight()) / 2);
            image.relocate((getWidth() - b.getWidth()) / 2 + Math.clamp(x * getWidth(), -dx, dx),
                    (getHeight() - b.getHeight()) / 2 + Math.clamp(y * getHeight(), -dy, dy));
        }
    }

    @Override public void close() {
        subscriptions.forEach(Subscription::close);
        views.forEach(view -> view.image.setImage(null));
    }
}
