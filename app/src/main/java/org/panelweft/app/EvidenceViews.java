package org.panelweft.app;

import java.util.*;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

final class EvidenceViews implements TabProvider, NavigationContribution {
    private final ProjectRuntime runtime;
    private final FxWorkbench host;

    static void install(ProjectRuntime runtime, FxWorkbench host) {
        var evidence = new EvidenceViews(runtime, host);
        var navigation = new ArrayList<>(StartViews.navigation());
        navigation.add(1, evidence);
        host.register(navigation, List.of(new StartViews.Tools(), evidence.picker()),
                List.of(new StartViews(runtime, host), evidence));
    }

    EvidenceViews(ProjectRuntime runtime, FxWorkbench host) {
        this.runtime = runtime;
        this.host = host;
    }

    static Location at(View view, Session session, Ref exact) {
        return new Location(view, session, exact == null ? null : exact.asset(), exact, null, null,
                null, null, null, null, null, null);
    }

    @Override public String key() { return "app.impact"; }
    @Override public String label() { return "影响"; }
    @Override public boolean visible(Optional<Session> session) { return session.isPresent(); }
    @Override public Location destination(Optional<Session> session) { return at(View.IMPACT, session.orElseThrow(), null); }
    @Override public Set<View> views() { return Set.of(View.TRACE, View.IMPACT); }

    @Override public WorkspaceTab create(Location target) {
        return target.view() == View.TRACE ? new TraceTab(runtime, host, target) : new ImpactTab(runtime, host, target);
    }

    static String kind(Kind kind) {
        return switch (kind) {
            case NOVEL -> "原文";
            case CHAPTER -> "章节";
            case CHARACTER -> "角色";
            case SCENE -> "场景";
            case PROP -> "道具";
            case SCRIPT -> "脚本";
            case SHOT -> "分镜";
            case IMAGE -> "图片";
            case FRAME -> "画格";
            case PAGE -> "页面";
        };
    }

    static String position(String text) {
        return switch (text) {
            case "TOP" -> "上格";
            case "BOTTOM" -> "下格";
            case "FULL" -> "整格";
            default -> text;
        };
    }

    ToolPaneProvider picker() {
        return new ToolPaneProvider() {
            @Override public String key() { return "app.trace.assets"; }
            @Override public boolean supports(Location target) { return views().contains(target.view()); }
            @Override public PaneHandle create(Location target) { return new Picker(target.session()); }
        };
    }

    private final class Picker implements PaneHandle {
        private final Session session;
        private final TextField filter = new TextField();
        private final ListView<Summary> rows = new ListView<>();
        private final Label status = StartViews.label("", "muted");
        private final Button more = new Button("更多资产");
        private final VBox box = new VBox(10, StartViews.label("资产追溯", "tool-title"), filter, rows, status, more);
        private long ticket;
        private Window next;

        Picker(Session session) {
            this.session = session;
            box.getStyleClass().add("tool-panel");
            box.setPrefWidth(212);
            rows.setPrefWidth(178);
            VBox.setVgrow(rows, Priority.ALWAYS);
            filter.setPromptText("按名称查找");
            filter.textProperty().addListener((p, old, value) -> load(null));
            more.setOnAction(e -> load(next));
            rows.setPlaceholder(new Label("无匹配资产"));
            rows.setCellFactory(list -> new ListCell<>() {
                @Override protected void updateItem(Summary item, boolean empty) {
                    super.updateItem(item, empty);
                    setText(null);
                    setGraphic(empty ? null : new VBox(3, new Label(item.name()),
                            StartViews.label(kind(item.kind()) + " · V" + item.currentVersionNumber()
                                    + (item.active() ? "" : " · 停用"), "muted")));
                }
            });
            rows.setOnMouseClicked(e -> { if (e.getClickCount() == 2) open(); });
            var button = new Button("追溯所选版本");
            button.disableProperty().bind(rows.getSelectionModel().selectedItemProperty().isNull());
            button.setOnAction(e -> open());
            box.getChildren().add(button);
            load(null);
        }

        private void open() {
            var item = rows.getSelectionModel().getSelectedItem();
            if (item != null) host.open(at(View.TRACE, session, item.current()));
        }

        private void load(Window cursor) {
            long request = ++ticket;
            more.setDisable(true);
            status.setText("正在读取…");
            if (cursor == null) rows.getItems().clear();
            var window = cursor == null ? new Window(new Query(session, UUID.randomUUID()), 0, 40, null) : cursor;
            runtime.queries().search(window, new Filter(null, filter.getText(), Purpose.TRACE, true))
                    .whenCompleteAsync((result, error) -> {
                        if (request != ticket || !runtime.session().equals(Optional.of(session))) return;
                        if (error != null || result.status() != Status.OK) {
                            status.setText("列表失效，请重查");
                            next = null;
                        } else {
                            var page = result.value();
                            rows.getItems().addAll(page.items());
                            next = page.nextOffset() == null ? null
                                    : new Window(page.query(), page.nextOffset(), 40, page.revision());
                            status.setText("已载入 " + rows.getItems().size() + " 项");
                        }
                        more.setDisable(next == null && error == null && result.status() == Status.OK);
                    }, Platform::runLater);
        }

        @Override public Node node() { return box; }
        @Override public void close() { ticket++; }
    }
}
