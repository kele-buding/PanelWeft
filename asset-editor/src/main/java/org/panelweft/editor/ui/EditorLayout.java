package org.panelweft.editor.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.panelweft.editor.service.DraftCoordinator;
import org.panelweft.ui.Ui;

/** Shared sizing for workbench editors. The page scrolls, while actions wrap at button boundaries. */
final class EditorLayout {
    private EditorLayout() {}

    static ScrollPane scroll(Region page) {
        page.setPadding(new Insets(12, 16, 16, 16));
        page.setMinHeight(Region.USE_PREF_SIZE);
        var scroll = new ScrollPane(page);
        scroll.setMinSize(0, 0);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        return scroll;
    }

    static FlowPane actions(Node... children) {
        var group = new FlowPane(6, 6, children);
        group.setAlignment(Pos.CENTER_LEFT);
        group.setMinWidth(0);
        group.setPrefWrapLength(360);
        return group;
    }

    static Label wrap(Label label) {
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        label.setMaxWidth(Double.MAX_VALUE);
        label.visibleProperty().bind(label.textProperty().isNotEmpty());
        label.managedProperty().bind(label.visibleProperty());
        return label;
    }

    static HBox field(String title, TextField input) {
        var label = Ui.label(title, "section");
        label.setMinWidth(Region.USE_PREF_SIZE);
        label.setLabelFor(input);
        input.setAccessibleText(title);
        input.setMinWidth(80);
        HBox.setHgrow(input, Priority.ALWAYS);
        return Ui.row(8, label, input);
    }

    static TitledPane notes(TextField source, TextField change) {
        var section = Ui.section("来源和变更说明", new VBox(8, field("来源备注", source), field("变更说明", change)));
        section.setExpanded(false);
        return section;
    }

    static String draftStatus(DraftCoordinator drafts) {
        if (drafts.conflict()) return "未保存 · 草稿冲突";
        if (drafts.lastProblem() != null) return "未保存 · 暂存失败";
        if (drafts.putInFlight()) return "未保存 · 暂存中…";
        return drafts.lastHead() != null && drafts.lastAckedSequence() == drafts.sequence()
                ? "未保存 · 草稿已暂存" : "未保存";
    }
}
