package org.panelweft.app;

import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.TabPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;

/** A sibling of the editor, never a fake tab or a route that can be restored. */
final class EmptyEditor extends StackPane {
    private final VBox commands = new VBox(6);

    EmptyEditor(TabPane tabs, Runnable overview, Runnable find) {
        commands.setId("empty-workspace");
        commands.setAlignment(Pos.CENTER);
        commands.getChildren().setAll(Ui.button("返回项目概览", Icon.HOME, overview),
                Ui.button("搜索并打开资产", Icon.SEARCH, find));
        var empty = Bindings.isEmpty(tabs.getTabs());
        commands.visibleProperty().bind(empty);
        commands.managedProperty().bind(empty);
        tabs.visibleProperty().bind(empty.not());
        getChildren().setAll(tabs, commands);
    }

    void library(Runnable manage) {
        commands.getChildren().remove(2, commands.getChildren().size());
        if (manage != null) commands.getChildren().add(Ui.button("打开资产管理", Icon.FOLDER, manage));
    }
}
