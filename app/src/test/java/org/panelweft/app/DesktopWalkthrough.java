package org.panelweft.app;

import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Shared UI actions for a real production Desktop. All data mutations go through the windows. */
abstract class DesktopWalkthrough {
    final LifecycleProbe windows;
    final Desktop desktop;
    final Path out;
    Desktop.ProjectWindow project;
    Stage stage;
    FxWorkbench host;
    DesktopWalkthrough(LifecycleProbe windows, Path out) {
        this.windows = windows;
        this.desktop = windows.desktop();
        this.out = out;
    }

    void use(Desktop.ProjectWindow window) {
        project = window;
        stage = window.stage();
        host = window.host();
    }

    Tab selectedTab() { return host.tabs().getSelectionModel().getSelectedItem(); }
    WorkspaceTab tab() { return active(project); }
    Node find(String id) { return tab().content().lookup("#" + id); }
    Detail detail(Ref ref) { return ok(project.runtime().queries().detail(query(project), ref)); }
    List<AssetId> order() { return ok(project.runtime().structures().order(query(project), OrderKind.PAGES)).members(); }
    void select(Tab item) throws Exception { change(() -> host.tabs().getSelectionModel().select(item)); }

    int count(String source, Object... bindings) {
        return SqliteProjectStorage.inspect(project.context().project().directory(), () ->
                SqliteProjectStorage.sql().query("SELECT count(*) FROM " + source,
                        row -> row.getInt(1), bindings).getFirst());
    }

    void press(String id) throws Exception {
        until(() -> find(id) instanceof Button b && fireWhenReady(b));
    }

    static Button button(Node root, String text) {
        return root.lookupAll(".button").stream().filter(n -> n instanceof Button b && text.equals(b.getText())
                && b.isVisible() && !b.isDisabled()).map(Button.class::cast).findFirst().orElse(null);
    }

    void command(String text) throws Exception {
        until(() -> fireWhenReady(button(tab().content(), text)));
    }

    // Resolve and click in a single FX turn. A refresh can replace the inspector between pulses.
    private static boolean fireWhenReady(Button button) {
        if (button == null || button.isDisabled() || !button.isVisible()) return false;
        button.fire();
        return true;
    }

    void answer(ButtonType decision) throws Exception {
        until(() -> owned(stage) != null && owned(stage).getScene().getRoot() instanceof DialogPane);
        change(() -> ((Button) ((DialogPane) owned(stage).getScene().getRoot()).lookupButton(decision)).fire());
        until(() -> owned(stage) == null);
    }

    void panel(String id) throws Exception {
        if (!fx(() -> selected(stage, id))) click(stage, "#nav-" + id);
        until(() -> selected(stage, id) && stage.getScene().lookup("#side-" + id) != null);
    }

    void picture() throws Exception {
        until(() -> tab().content().lookupAll(".image-view").stream()
                .anyMatch(n -> n instanceof ImageView image && image.getImage() != null));
    }

    void capture(String name) throws Exception {
        Thread.sleep(220); // allow the CSS transition to finish before taking the screenshot
        save(name, fx(() -> raster(stage.getScene().snapshot(null))));
    }

    void save(String name, java.awt.image.BufferedImage image) throws Exception {
        check(ImageIO.write(image, "png", out.resolve(name + ".png").toFile()), "Could not save " + name);
        System.out.println(name + " " + image.getWidth() + "x" + image.getHeight());
    }

    void large(String name, int w, int h) throws Exception {
        var screen = fx(() -> javafx.stage.Screen.getPrimary().getVisualBounds());
        if (screen.getWidth() >= w && screen.getHeight() >= h + 32) {
            size(stage, w, h);
            capture(name);
        } else save(name + "-layout", fx(() -> {
            var root = (Region) host.root();
            double width = root.getWidth(), height = root.getHeight();
            try {
                root.resize(w, h);
                root.applyCss();
                root.layout();
                return raster(root.snapshot(null, new WritableImage(w, h)));
            } finally {
                root.resize(width, height);
                root.layout();
            }
        }));
        size(stage, 1200, 740);
    }

    void captureDialog(Stage dialog, String name) throws Exception {
        Thread.sleep(150);
        save(name, fx(() -> raster(dialog.getScene().snapshot(null))));
    }

    TreeCell<?> cell(String name) {
        var tree = (TreeView<?>) node(stage, "#asset-tree");
        return tree.isDisabled() ? null : tree.lookupAll(".tree-cell").stream()
                .filter(n -> n instanceof TreeCell<?> c && !c.isEmpty()
                        && c.lookup(".tree-asset") instanceof Label l && name.equals(l.getText()))
                .map(TreeCell.class::cast).findFirst().orElse(null);
    }

    void asset(String name) throws Exception {
        panel("library");
        input(stage, "asset-search", name);
        until(() -> cell(name) != null);
        change(() -> cell(name).fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5,
                MouseButton.PRIMARY, 2, false, false, false, false, false, false, false, false, false, true, null)));
    }

    void sample(boolean beforeChange) throws Exception {
        var welcome = windows.launcher();
        click(welcome, "#sample-project");
        until(() -> owned(welcome) != null);
        var dialog = fx(() -> owned(welcome));
        if (beforeChange) click(dialog, "#sample-before-change");
        input(dialog, "sample-parent", windows.root().toString());
        until(() -> !node(dialog, "#sample-submit").isDisabled()
                && ((Label) node(dialog, "#sample-directory")).getText().startsWith(windows.root().toString()));
        click(dialog, "#sample-submit");
        until(() -> desktop.windows().size() == 1);
        use(fx(() -> desktop.windows().getFirst()));
        pictures(stage);
    }

    Stage modal(String id, String ready) throws Exception {
        until(() -> find(id) instanceof Button b && !b.isDisabled());
        Platform.runLater(() -> ((Button) find(id)).fire());
        until(() -> owned(stage) != null && owned(stage).getScene().lookup("#" + ready) != null);
        return fx(() -> owned(stage));
    }

}
