package org.panelweft.generation.workspace;

import java.io.IOException;
import java.util.concurrent.CompletionStage;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** Never decode untrusted files or open project paths here. Core owns the read lease and pixel budget. */
final class Picture extends VBox {
    private final StudioTab owner;
    private final ImageView screen = new ImageView();
    private final StackPane surface = new StackPane(screen);
    private final Label status = StudioTab.wrap("读取中…");
    private final String title;
    private ResourceId resource;
    private boolean expanded;
    private int revision;
    private boolean compact;

    Picture(StudioTab owner, String title) {
        super(6);
        this.owner = owner;
        this.title = title;
        screen.setPreserveRatio(true);
        surface.setMinWidth(0);
        surface.setPrefHeight(220);
        surface.setMinHeight(Region.USE_PREF_SIZE);
        surface.setMaxHeight(Region.USE_PREF_SIZE);
        surface.getStyleClass().add("thumbnail-view");
        screen.fitWidthProperty().bind(surface.widthProperty());
        screen.fitHeightProperty().bind(surface.heightProperty());
        setAlignment(Pos.CENTER);
        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        var zoom = Ui.button("查看大图", Icon.FIT, () -> {});
        zoom.setOnAction(event -> {
            expanded = !expanded;
            surface.setPrefHeight(expanded ? 740 : compact ? 128 : 220);
            if (compact) setPrefWidth(expanded ? 320 : 168);
            zoom.setText(expanded ? "收起" : "查看大图");
            if (resource != null) load(resource);
        });
        getChildren().setAll(surface, status, zoom);
    }

    void compact() {
        compact = true;
        surface.setPrefHeight(128);
        setPrefWidth(168);
    }

    Picture from(Ref ref) {
        owner.studio.assets.detail(owner.studio.query(), ref).whenCompleteAsync((result, failure) -> {
            if (owner.closed) return;
            if (failure == null && result.value() != null && result.value().content() instanceof ImageContent image)
                load(image.resource());
            else status.setText(title + " · 原图不可读");
        }, owner.studio::runLater);
        return this;
    }

    Picture load(ResourceId id) {
        resource = id;
        int stamp = ++revision;
        int edge = expanded ? 1600 : 640;
        read(owner.studio, id, edge).whenCompleteAsync((image, error) -> {
            if (owner.closed || stamp != revision) return;
            screen.setImage(image);
            status.setText(image == null ? title + " · 原图不可读或占用中，请重新读取" : title);
        }, owner.studio::runLater);
        return this;
    }

    static CompletionStage<Image> read(GenerationWorkspace studio, ResourceId id, int edge) {
        CompletionStage<Result<ImageHandle>> read = studio.resources.acquire(studio.query(),
                new ReadImage(id, ReadUse.THUMBNAIL, edge, edge, null));
        return read.thenApplyAsync(result -> {
            if (result.status() != Status.OK) return null;
            try (var handle = result.value()) {
                if (!id.equals(handle.info().id()) || handle.info().access() != Access.AVAILABLE) return null;
                try (var stream = handle.stream()) {
                    var picture = new Image(stream, edge, edge, true, true);
                    return picture.isError() ? null : picture;
                }
            } catch (IOException error) {
                return null;
            }
        });
    }
}
