package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.panelweft.ui.ThemeManager;
import org.panelweft.ui.Theme;
import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** PageWorkbenchProbe's fresh two-page sample, with actual Core output grants and PNG files. */
record ExportDialogProbe(Stage owner, ThemeManager themes, Runnable open, Path exports, Path out) {
    static void verify(Stage owner, ThemeManager themes, Runnable open, Path exports, Path out) throws Exception {
        new ExportDialogProbe(owner, themes, open, exports, out).verify();
    }

    private Stage dialog() {
        return Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                .filter(stage -> stage.getOwner() == owner && "导出 PNG".equals(stage.getTitle()))
                .findFirst().orElse(null);
    }

    private Control control(String name) {
        return (Control) dialog().getScene().lookup("#export-" + name);
    }

    private String status() { return ((Label) control("status")).getText(); }
    private void press(String name) throws Exception {
        until(() -> control(name) instanceof ButtonBase b && b.isVisible() && !b.isDisabled());
        change(() -> ((ButtonBase) control(name)).fire());
    }

    private void capture(String name) throws Exception {
        var stage = fx(this::dialog);
        change(() -> stage.setWidth(380));
        until(() -> stage.getScene().getWidth() == 380);
        var image = fx(() -> raster(stage.getScene().snapshot(null)));
        check(ImageIO.write(image, "png", out.resolve("export-" + name + ".png").toFile()), "Capture failed");
        change(() -> {
            for (var node : stage.getScene().getRoot().lookupAll("*")) {
                if (!(node instanceof ButtonBase button) || !button.isVisible()) continue;
                var bounds = node.localToScene(node.getLayoutBounds());
                check(bounds.getMaxX() <= stage.getScene().getWidth() + 1 && bounds.getMinX() >= 0,
                        "Button outside dialog " + button.getText());
                check(button.getWidth() + 1 >= button.prefWidth(-1), "Clipped " + button.getText());
            }
        });
    }

    private void launch() throws Exception {
        Platform.runLater(open);
        until(() -> dialog() != null && control("next") != null);
    }

    private void confirm() throws Exception {
        press("next");
        until(() -> control("sample").isVisible() && !control("sample").isDisabled());
        check(fx(() -> control("next").isDisabled()), "No separate sample gate");
        press("sample");
    }

    private void verify() throws Exception {
        change(() -> themes.set(Theme.LIGHT));
        launch();
        press("all");
        press("next");
        until(() -> status().contains("未完成"));
        change(() -> {
            ((TextField) control("first")).setText("1");
            ((TextField) control("last")).setText("2");
        });
        confirm();
        capture("light-sample");
        press("next");
        until(() -> status().equals("已发布 2 / 2 页"));
        capture("light-results");
        press("close");
        until(() -> dialog() == null);
        var first = exports.resolve("PanelWeft-样稿-0001.png");
        check(ImageIO.read(first.toFile()).getWidth() == 1200, "Wrong first PNG");
        check(ImageIO.read(exports.resolve("PanelWeft-样稿-0002.png").toFile()).getHeight() == 1700,
                "Wrong second PNG");

        change(() -> themes.set(Theme.DARK));
        byte[] old = { 4, 5, 6 };
        Files.write(first, old);
        for (boolean accept : new boolean[] {false, true}) {
            launch();
            confirm();
            press("next");
            until(() -> control("overwrite-1") != null);
            check(fx(() -> control("next").isDisabled()), "Overwrite unguarded");
            press("overwrite-1");
            check(fx(() -> control("next").isDisabled()), "One stamp approved every page");
            capture("dark-overwrite");
            if (accept) {
                press("overwrite-2");
                press("next");
                until(() -> status().equals("已发布 2 / 2 页"));
                check(ImageIO.read(first.toFile()).getWidth() == 1200, "Overwrite not applied");
            }
            press("close");
            until(() -> dialog() == null);
            if (!accept) check(Arrays.equals(old, Files.readAllBytes(first)), "Abandon changed saved file");
            try (var files = Files.list(exports)) { check(files.count() == 2, "Leaked temporary"); }
        }
        launch();
        change(() -> {
            ((Button) control("next")).fire();
            ((Button) control("close")).fire();
        });
        until(() -> dialog() == null);
        System.out.println("PASS range, sample, publish, per-file overwrite, decline, cancel preview, light/dark 380px");
    }
}
