package org.panelweft.app;

import java.util.*;
import java.util.function.Consumer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** Session-local grouped lists. Keep the nodes and their expansion, scroll and local selection while hidden. */
abstract class RecordPanel implements SidePanelHandle {
    final ProjectRuntime runtime;
    final FxWorkbench host;
    final Session session;
    final VBox body = new VBox();
    private final ScrollPane scroll = new ScrollPane(body);
    private final Label message = note("");
    private final PauseTransition reload = new PauseTransition(Duration.millis(130));
    private final Subscription notices;
    private final Button refresh;
    private Button selected;
    private boolean stale = true;
    private boolean visible;
    private boolean closed;

    RecordPanel(ProjectRuntime runtime, FxWorkbench host, Session session, String title, Set<Topic> topics) {
        this.runtime = runtime;
        this.host = host;
        this.session = session;
        refresh = Ui.icon(Icon.REFRESH, "刷新" + title, this::refresh);
        body.getStyleClass().add("side-list");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinSize(0, 0);
        message.visibleProperty().bind(message.textProperty().isNotEmpty());
        message.managedProperty().bind(message.visibleProperty());
        body.getChildren().add(message);
        reload.setOnFinished(e -> refresh());
        notices = runtime.events().subscribe(Optional.of(session), topics, event -> Platform.runLater(() -> {
            if (closed) return;
            stale = true;
            if (visible) reload.playFromStart();
        }));
    }

    @Override public Node node() { return scroll; }
    @Override public List<Node> actions() { return List.of(refresh); }
    @Override public void activate() {
        visible = true;
        if (stale) refresh();
    }
    @Override public void deactivate() {
        visible = false;
        reload.stop();
    }
    @Override public void close() {
        closed = true;
        deactivate();
        notices.close();
        selected = null;
        body.getChildren().clear();
    }

    private void refresh() {
        if (closed || !visible) return;
        reload.stop();
        stale = false;
        message.setText("");
        read();
    }

    abstract void read();

    final void failed(Code code) {
        stale = true;
        message.setText(Feedback.describe(code) + "。请刷新。");
        ActivityBar.mark(message, "error", true);
    }

    final void route(Location location, Consumer<WorkspaceTab> onOpen) {
        host.open(location).thenAccept(result -> {
            if (closed || !runtime.session().equals(Optional.of(session))) return;
            if (result.status() == Status.OK) {
                var tab = host.tabs().getSelectionModel().getSelectedItem();
                if (tab != null) onOpen.accept((WorkspaceTab) tab.getUserData());
            } else if (result.problem().code() != Code.STALE_QUERY) failed(result.problem().code());
        });
    }

    static Label note(String text) {
        var label = Ui.label(text, "side-note");
        label.setMinWidth(0);
        label.setWrapText(true);
        return label;
    }

    static TitledPane group(String title, VBox rows) {
        var section = Ui.section(title, rows);
        section.getStyleClass().add("side-group");
        section.setMinWidth(0);
        return section;
    }

    final Button row(String id, String title, Icon icon, Runnable action) {
        var button = Ui.describe(new Button(title, icon.node()), title);
        button.getStyleClass().add("side-row");
        button.setId(id);
        button.setMaxWidth(Double.MAX_VALUE);
        button.setMinWidth(0);
        if (selected != null && selected.getId().equals(id)) select(button);
        button.setOnAction(e -> {
            select(button);
            action.run();
        });
        return button;
    }

    private void select(Button button) {
        if (selected != null) ActivityBar.mark(selected, "selected", false);
        selected = button;
        ActivityBar.mark(button, "selected", true);
    }
}
