package org.panelweft.ui.examples;

import java.util.Optional;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.layout.VBox;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.ui.Icon;
import org.panelweft.ui.LatestRequest;
import org.panelweft.ui.Location;
import org.panelweft.ui.PaneHandle;
import org.panelweft.ui.ThumbnailService;
import org.panelweft.ui.ThumbnailView;
import org.panelweft.ui.ToolPaneProvider;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;

/** Optional read-only tool for a trace target. Compiled with tests, never registered by the app. */
public record VersionPreviewExample(AssetQueryService queries, ThumbnailService thumbnails,
                                    Supplier<Optional<Session>> current) implements ToolPaneProvider {
    @Override public String key() { return "example.version-preview"; }

    @Override public boolean supports(Location target) {
        return target.view() == View.TRACE && target.session() != null && target.exact() != null;
    }

    @Override public PaneHandle create(Location target) {
        if (!supports(target)) throw new IllegalArgumentException("需要指定引用版本");
        var latest = new LatestRequest(current, Platform::runLater);
        var name = Ui.label("正在读取…", "muted");
        name.setWrapText(true);
        var preview = new ThumbnailView(thumbnails, Icon.IMAGE.node(24));
        preview.setVisible(false);
        preview.managedProperty().bind(preview.visibleProperty());
        var section = Ui.section("引用版本", new VBox(8, name, preview));
        var request = latest.start(target.session());
        queries.detail(request, target.exact()).whenComplete((answer, failure) ->
                latest.deliver(request, answer, result -> {
                    if (failure != null || result == null || result.status() != Status.OK
                            || !target.exact().equals(result.value().info().ref())) {
                        name.setText("无法读取此版本");
                        name.getStyleClass().add("error");
                        return;
                    }
                    var detail = result.value();
                    name.setText(detail.name() + " · V" + detail.info().versionNumber());
                    name.setGraphic(Icon.kind(detail.kind()).node());
                    switch (detail.kind()) {
                        case IMAGE, FRAME, PAGE -> {
                            preview.setVisible(true);
                            preview.show(target.session(), target.exact());
                        }
                        default -> { }
                    }
                }, ignored -> { }));
        return new PaneHandle() {
            @Override public Node node() { return section; }
            @Override public void close() {
                latest.invalidate();
                preview.close();
            }
        };
    }
}
