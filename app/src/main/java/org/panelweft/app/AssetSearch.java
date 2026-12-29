package org.panelweft.app;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.value.ObservableValue;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.util.Duration;
import org.panelweft.api.*;
import org.panelweft.ui.*;

/** One independent search and revision cursor per side panel. Neither owns the other panel's selection. */
final class AssetSearch implements AutoCloseable {
    final TextField field = new TextField();
    final HBox bar;
    final Label status = Ui.label("", "muted");
    private final Button more = new Button("加载更多");
    final HBox footer = Ui.row(4, status, Ui.spacer(), more);
    private final PauseTransition pause = new PauseTransition(Duration.millis(160));
    private final EvidencePages<Summary> pages;
    private final ProjectRuntime runtime;
    private final TreeView<?> tree;
    private final BiConsumer<Boolean, List<Summary>> render;
    private final Subscription events;
    private int count;
    private Kind kind;
    private boolean closed;
    private Runnable submit;

    /** Both trees follow this window's title without recreating or re-querying their children. */
    static <T> TreeItem<T> projectRoot(ObservableValue<String> name, Function<String, T> row) {
        var root = new TreeItem<T>();
        root.valueProperty().bind(name.map(value -> row.apply(value.isBlank() ? "项目" : value)));
        root.setExpanded(true);
        return root;
    }

    AssetSearch(ProjectRuntime runtime, Session session, TreeView<?> tree, String id,
                BiConsumer<Boolean, List<Summary>> render, Runnable changed) {
        this.runtime = runtime;
        this.tree = tree;
        this.render = render;
        pages = new EvidencePages<>(session, runtime::session, Platform::runLater,
                runtime.display()::captions, more::setDisable);
        tree.setId(id + "-tree");
        tree.setMinSize(0, 60);
        tree.setPrefWidth(180);
        VBox.setVgrow(tree, Priority.ALWAYS);
        field.setId(id + "-search");
        field.setPromptText("搜索资产名称");
        field.setMinWidth(0);
        HBox.setHgrow(field, Priority.ALWAYS);
        var clear = Ui.icon(Icon.CLOSE, "清空搜索", field::clear);
        clear.visibleProperty().bind(field.textProperty().isNotEmpty());
        clear.managedProperty().bind(clear.visibleProperty());
        bar = Ui.row(4, Icon.SEARCH.node(), field, clear);
        bar.getStyleClass().add("search-field");
        pause.setOnFinished(e -> read(true));
        field.textProperty().addListener((p, old, value) -> {
            pages.clear();
            submit = null;
            tree.setDisable(true);
            pause.playFromStart();
        });
        status.setMinWidth(0);
        more.getStyleClass().add("flat");
        more.managedProperty().bind(more.visibleProperty());
        more.setOnAction(e -> read(tree.isDisable() || !pages.more() || pages.stale()));
        events = runtime.events().subscribe(Optional.of(session),
                EnumSet.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED, Topic.ASSET_STATE_CHANGED,
                        Topic.ISSUES_CHANGED, Topic.LINKS_CHANGED), e -> Platform.runLater(() -> {
                    if (!closed && runtime.session().filter(session::equals).isPresent()) {
                        changed.run();
                        pause.playFromStart();
                    }
                }));
    }

    void category(Kind kind) {
        this.kind = kind;
        field.clear();
        refresh();
    }

    void onDown(Runnable focusResult) {
        field.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.DOWN) {
                submit(focusResult);
                e.consume();
            }
        });
    }

    boolean matching() { return !field.getText().isBlank(); }

    void refresh() {
        submit = null;
        read(true);
    }

    // Pressing Enter during debounce must open the new match, never a stale row.
    void submit(Runnable action) {
        if (!tree.isDisable()) action.run();
        else {
            submit = action;
            read(true);
        }
    }

    void cancelSubmit() { submit = null; }

    private void read(boolean reset) {
        if (closed) return;
        pause.stop();
        if (reset) tree.setDisable(true);
        status.setText("正在查询…");
        more.setVisible(false);
        var filter = new Filter(kind, field.getText(), Purpose.TRACE, true);
        pages.read(reset, window -> runtime.queries().search(window, filter), rows -> Set.of(), (page, labels) -> {
            count = (reset ? 0 : count) + page.items().size();
            tree.setDisable(false);
            status.setText(count == 0 ? (matching() ? "没有匹配的资产" : "暂无资产") : count + " 项资产");
            more.setText("加载更多");
            more.setVisible(pages.more());
            render.accept(reset, page.items());
            var action = submit;
            submit = null;
            if (action != null && count > 0) action.run();
        }, code -> {
            submit = null;
            status.setText(code == Code.STALE_QUERY ? "清单已变化" : "读取失败");
            more.setText("重新查询");
            more.setVisible(true);
        });
    }

    @Override public void close() {
        closed = true;
        submit = null;
        pause.stop();
        pages.clear();
        events.close();
    }
}
