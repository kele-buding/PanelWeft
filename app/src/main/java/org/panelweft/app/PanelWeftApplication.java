package org.panelweft.app;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;
import org.panelweft.api.Status;
import org.panelweft.ui.Location;

public final class PanelWeftApplication extends Application {
    private FxWorkbench workbench;

    @Override public void start(Stage window) {
        // No project is active until the real project coordinator is installed.
        workbench = new FxWorkbench(Optional::empty);
        workbench.register(StartViews.navigation(), List.of(new StartViews.Tools()), List.of(new StartViews()));
        var scene = new Scene(workbench.root(), 1060, 700);
        var stylesheet = Objects.requireNonNull(getClass().getResource("workbench.css"));
        scene.getStylesheets().add(stylesheet.toExternalForm());
        window.setTitle("PanelWeft");
        window.setScene(scene);
        window.setMinWidth(720);
        window.setMinHeight(480);
        window.setOnCloseRequest(event -> {
            if (!workbench.allClean()) {
                event.consume();
                workbench.notifyUser("请先处理未保存的编辑", Optional.empty());
            }
        });
        openStartPage(StartViews.HOME);
        window.show();
        if (getParameters().getRaw().contains("--smoke")) {
            smoke(window);
        }
    }

    private void openStartPage(Location target) {
        // The built-in read-only views have no asynchronous dependencies.
        var result = workbench.open(target).toCompletableFuture().getNow(null);
        if (result == null || result.status() != Status.OK) {
            throw new IllegalStateException("工作台启动视图不可用");
        }
    }

    private void smoke(Stage window) {
        var root = workbench.root();
        var tabs = (TabPane) root.lookup(".tab-pane");
        if (!window.isShowing() || tabs == null || tabs.getTabs().size() != 1
                || root.lookupAll(".tool-panel").size() != 1) {
            throw new IllegalStateException("工作台初始布局不完整");
        }
        var first = tabs.getSelectionModel().getSelectedItem();
        var firstTools = root.lookup(".tool-panel");
        openStartPage(StartViews.SETTINGS);
        if (tabs.getSelectionModel().getSelectedItem() == first || firstTools.getParent() != null) {
            throw new IllegalStateException("工作台未切换标签与工具面板");
        }
        openStartPage(StartViews.HOME);
        if (tabs.getTabs().size() != 2 || tabs.getSelectionModel().getSelectedItem() != first) {
            throw new IllegalStateException("工作台未复用已有标签");
        }
        workbench.close();
        if (!tabs.getTabs().isEmpty() || root.lookup(".tool-panel") != null) {
            throw new IllegalStateException("工作台退出时未释放视图");
        }
        window.close();
        System.out.println("PanelWeft smoke passed (JavaFX window, tab routing, tool panes and disposal)");
    }

    @Override public void stop() {
        if (workbench != null) workbench.close();
    }
}
