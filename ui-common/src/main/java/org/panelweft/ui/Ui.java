package org.panelweft.ui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Window;

public final class Ui {
    private Ui() {}

    public static Button button(String title, Icon glyph, Runnable action) {
        var button = new Button(title, glyph.node());
        button.setOnAction(e -> action.run());
        return button;
    }

    public static <T extends ButtonBase> T describe(T button, String text) {
        button.setAccessibleText(text);
        button.setTooltip(new Tooltip(text));
        return button;
    }

    public static Button icon(Icon glyph, String text, Runnable action) {
        var b = describe(button("", glyph, action), text);
        b.getStyleClass().add("icon-button");
        return b;
    }

    public static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }

    public static HBox row(int gap, Node... children) {
        var row = new HBox(gap, children);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    public static HBox toolbar(Node... children) {
        var result = row(6, children);
        result.getStyleClass().add("toolbar");
        return result;
    }

    public static Region spacer() {
        var node = new Region();
        HBox.setHgrow(node, Priority.ALWAYS);
        return node;
    }

    public static Label badge(String text, String tone) {
        var label = label(text, "badge");
        label.getStyleClass().add(tone);
        return label;
    }

    public static TitledPane section(String name, Node contents) {
        var section = new TitledPane(name, contents);
        section.setAnimated(false);
        section.setExpanded(true);
        return section;
    }

    public static Alert confirmation(Window owner, String title, String message) {
        var alert = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.YES, ButtonType.NO);
        alert.initOwner(owner);
        if (owner != null) alert.initModality(Modality.WINDOW_MODAL);
        alert.setHeaderText(title);
        alert.setTitle(title);
        alert.setGraphic(Icon.WARNING.node(22));
        var pane = alert.getDialogPane();
        pane.setPrefWidth(450);
        var content = new Label(message);
        content.setWrapText(true);
        content.setMinHeight(Region.USE_PREF_SIZE);
        content.getStyleClass().add("content");
        pane.setContent(content);
        var yes = (Button) pane.lookupButton(ButtonType.YES);
        yes.setText("确认");
        yes.getStyleClass().add("primary");
        ((Button) pane.lookupButton(ButtonType.NO)).setText("取消");
        return alert;
    }
}
