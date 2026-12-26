package org.panelweft.app;

import java.util.*;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.input.KeyCode;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** A virtualized index of the visible graph's exact image-bearing versions. */
final class GraphStrip extends VBox {
    private final GraphTab owner;
    private final ListView<Ref> list = new ListView<>();
    private final Label count = Ui.label("", "muted");

    GraphStrip(GraphTab owner) {
        this.owner = owner;
        var title = Ui.row(12, Ui.label("图片预览", "section"), count, Ui.spacer(),
                Ui.icon(Icon.DOWN, "收起图片预览", () -> owner.host.panes().strip(false)));
        title.getStyleClass().add("strip-title");
        list.setAccessibleText("图片版本，按回车定位");
        list.setOrientation(Orientation.HORIZONTAL);
        list.setFixedCellSize(142);
        list.setCellFactory(v -> new Picture());
        list.setMinHeight(0);
        list.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) locate(list.getSelectionModel().getSelectedItem());
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        getChildren().setAll(title, list);
        getStyleClass().add("filmstrip");
    }

    private void locate(Ref ref) {
        if (ref == null || !owner.ready()) return;
        owner.select(ref, false);
        owner.canvas.center(ref);
    }

    static boolean hasImage(Kind kind) {
        return kind == Kind.FRAME || kind == Kind.IMAGE || kind == Kind.PAGE;
    }

    boolean empty() { return list.getItems().isEmpty(); }

    void display() {
        list.getItems().setAll(owner.scene.nodes().keySet().stream()
                .filter(r -> hasImage(owner.labels.get(r).kind()))
                .sorted(Comparator.comparingDouble((Ref r) -> owner.geometry.positions().get(r).x())
                        .thenComparingDouble(r -> owner.geometry.positions().get(r).y())).toList());
        count.setText(list.getItems().size() + " 个版本");
        list.refresh();
    }

    void select(Ref ref) {
        int index = list.getItems().indexOf(ref);
        if (index < 0) list.getSelectionModel().clearSelection();
        else {
            list.getSelectionModel().select(index);
            list.scrollTo(index);
        }
    }

    void clear() { list.getItems().clear(); }

    private final class Picture extends ListCell<Ref> {
        final ThumbnailView preview = new ThumbnailView(owner.host.thumbnails(), Icon.IMAGE.node());
        final Label title = Ui.label("", "muted");
        final VBox box = new VBox(4, preview, title);

        Picture() {
            title.setMinHeight(Region.USE_PREF_SIZE);
            title.setMaxWidth(122);
            box.setPrefWidth(122);
            preview.setMaxHeight(Region.USE_PREF_SIZE);
            preview.prefHeightProperty().bind(list.heightProperty().subtract(46));
            VBox.setVgrow(preview, Priority.ALWAYS);
            box.setMinHeight(0);
            box.setMaxHeight(Region.USE_PREF_SIZE);
            setOnMouseClicked(e -> { if (e.isStillSincePress()) locate(getItem()); });
            visibleProperty().addListener((p, before, after) -> updatePreview());
        }

        private void updatePreview() {
            if (isVisible() && !isEmpty() && getItem() != null) preview.show(owner.session, getItem());
            else preview.clear();
        }

        @Override protected void updateItem(Ref ref, boolean empty) {
            super.updateItem(ref, empty);
            updatePreview();
            if (ref == null || empty) {
                setGraphic(null);
                setTooltip(null);
                return;
            }
            String name = owner.name(ref);
            title.setText(name);
            setAccessibleText(name);
            setTooltip(new Tooltip(name));
            setGraphic(box);
        }
    }
}
