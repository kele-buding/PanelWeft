package org.panelweft.ui;

import java.util.Objects;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;
import org.panelweft.api.Subscription;

/**
 * A reusable, aspect-preserving preview for an inspector or virtualized cell. Call show on item
 * changes, clear when a cell becomes empty, and close when its owner closes. All methods run on FX.
 */
public final class ThumbnailView extends StackPane implements AutoCloseable {
    private static final PseudoClass LOADING = PseudoClass.getPseudoClass("loading");
    private static final PseudoClass BUSY = PseudoClass.getPseudoClass("busy");
    private static final PseudoClass ERROR = PseudoClass.getPseudoClass("error");
    private final ThumbnailService service;
    private final ImageView image = new ImageView();
    private final Label message = new Label();
    private final VBox placeholder;
    private Subscription request;
    private Session session;
    private Ref exact;

    public ThumbnailView(ThumbnailService service, Node fallback) {
        this.service = Objects.requireNonNull(service);
        getStyleClass().add("thumbnail-view");
        image.setPreserveRatio(true);
        image.setSmooth(true);
        image.setManaged(false);
        image.fitWidthProperty().bind(widthProperty());
        image.fitHeightProperty().bind(heightProperty());
        image.visibleProperty().bind(widthProperty().greaterThan(0).and(heightProperty().greaterThan(0)));
        message.getStyleClass().add("thumbnail-message");
        message.setWrapText(true);
        message.managedProperty().bind(message.visibleProperty());
        placeholder = new VBox(4, Objects.requireNonNull(fallback), message);
        placeholder.setAlignment(Pos.CENTER);
        placeholder.managedProperty().bind(placeholder.visibleProperty());
        placeholder.getStyleClass().add("thumbnail-placeholder");
        getChildren().addAll(image, placeholder);
        setMinSize(0, 0);
        setPrefSize(160, 100);
        sceneProperty().addListener((observable, previous, next) -> update());
        visibleProperty().addListener((observable, previous, next) -> update());
        clear();
    }

    public void show(Session session, Ref exact) {
        this.session = Objects.requireNonNull(session);
        this.exact = Objects.requireNonNull(exact);
        update();
    }

    public void clear() {
        session = null;
        exact = null;
        update();
    }

    private void update() {
        if (request != null) request.close();
        request = null;
        Motion.cancel(image);
        image.setImage(null);
        placeholder.setVisible(true);
        message.setVisible(false);
        boolean active = exact != null && getScene() != null && isVisible();
        pseudoClassStateChanged(LOADING, active);
        pseudoClassStateChanged(BUSY, false);
        pseudoClassStateChanged(ERROR, false);
        if (!active) return;
        request = service.request(session, exact, preview -> {
            pseudoClassStateChanged(LOADING, false);
            pseudoClassStateChanged(BUSY, preview.busy());
            pseudoClassStateChanged(ERROR, preview.image() == null && !preview.busy() && !preview.empty());
            image.setImage(preview.image());
            if (preview.image() != null) Motion.image(image);
            placeholder.setVisible(preview.image() == null);
            message.setText(preview.message());
            message.setVisible(!preview.empty() && !preview.message().isBlank());
            requestLayout();
        });
    }

    @Override protected void layoutChildren() {
        super.layoutChildren();
        var bounds = image.getLayoutBounds();
        image.relocate((getWidth() - bounds.getWidth()) / 2, (getHeight() - bounds.getHeight()) / 2);
    }

    @Override public void close() { clear(); }
}
