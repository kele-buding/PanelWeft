package org.panelweft.app;

import java.util.*;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.core.GraphQuery;
import org.panelweft.ui.*;

/** Presentation only. The exact reference and the current version always occupy separate fields. */
final class GraphDetails extends ScrollPane {
    private final GraphTab owner;
    private final EvidenceRead current, detail, stepRead;
    private final Button stepLink = new Button();
    private final Label information = Ui.label("", "asset-summary");
    private final EvidencePages<VersionInfo> versions;
    private final Label kind = Ui.label("", "muted"), title = Ui.label("", "headline");
    private final Label actual = new Label(), latest = new Label(), state = new Label();
    private final Label count = Ui.label("", "muted");
    private final ThumbnailView preview;
    private final ListView<Edge> neighbors = new ListView<>();
    private final ListView<VersionInfo> history = new ListView<>();
    private final Button more = Ui.button("加载更多", Icon.DOWN, () -> history(false));
    private final VBox past = new VBox(4, history, more);
    private final Button expand, collapse;

    GraphDetails(GraphTab owner) {
        this.owner = owner;
        stepRead = new EvidenceRead(owner.session, owner.runtime::session, Platform::runLater);
        stepLink.setId("graph-step");
        stepLink.setGraphic(Icon.LAYOUT.node());
        stepLink.setVisible(false);
        stepLink.managedProperty().bind(stepLink.visibleProperty());
        stepLink.setMaxWidth(Double.MAX_VALUE);
        detail = new EvidenceRead(owner.session, owner.runtime::session, Platform::runLater);
        current = new EvidenceRead(owner.session, owner.runtime::session, Platform::runLater);
        versions = new EvidencePages<>(owner, more::setDisable);
        more.managedProperty().bind(more.visibleProperty());
        setFitToWidth(true);
        setHbarPolicy(ScrollBarPolicy.NEVER);
        getStyleClass().add("inspector-scroll");
        preview = new ThumbnailView(owner.host.thumbnails(), Icon.IMAGE.node(26));
        preview.setPrefHeight(150);
        preview.managedProperty().bind(preview.visibleProperty());
        preview.getStyleClass().add("cover");
        var heading = Ui.row(8, Ui.label("属性", "section"), Ui.label("/", "muted"), kind,
                Ui.spacer(), Ui.icon(Icon.RIGHT, "收起属性", () -> owner.host.panes().right(false)));
        title.setWrapText(true);
        state.setWrapText(true);
        state.setAlignment(Pos.CENTER_RIGHT);
        state.setMinWidth(0);
        var focus = Ui.button("聚焦此版本", Icon.LOCATE, () -> owner.host.graph(owner.selected, null));
        focus.getStyleClass().add("soft");
        focus.setMaxWidth(Double.MAX_VALUE);
        expand = Ui.icon(Icon.EXPAND, "展开相邻", owner::expand);
        collapse = Ui.icon(Icon.COLLAPSE, "收起相邻", owner::collapse);
        var links = Ui.row(6, Ui.label("相邻资产", "section"), count, Ui.spacer(), expand, collapse);
        neighbors.setFixedCellSize(44);
        neighbors.setPlaceholder(Ui.label("当前范围没有连线", "muted"));
        neighbors.setCellFactory(v -> new Neighbor());
        neighbors.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ENTER) locate(neighbors.getSelectionModel().getSelectedItem());
        });
        var inspect = Ui.icon(Icon.FILE, "查看资产", this::asset);
        var trace = Ui.icon(Icon.STACK, "依赖追溯", () -> owner.open(View.TRACE, owner.selected));
        var review = Ui.icon(Icon.CLOCK, "查看影响", () -> owner.open(View.IMPACT, owner.selected));
        var browse = Ui.icon(Icon.HISTORY, "查看历史", this::browse);
        var actions = Ui.row(12, inspect, browse, trace, review);
        actions.setAlignment(Pos.CENTER);
        information.setWrapText(true);
        information.setMinHeight(Region.USE_PREF_SIZE);
        information.setMinWidth(0);
        information.managedProperty().bind(information.textProperty().isNotEmpty());
        past.managedProperty().bind(past.visibleProperty());
        past.setVisible(false);
        history.setPrefHeight(142);
        history.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(VersionInfo info, boolean empty) {
                super.updateItem(info, empty);
                setGraphic(empty || info == null ? null : Ui.describe(
                        EvidenceTab.flat("V" + info.versionNumber() + (info.ref().equals(info.current()) ? "  当前" : "  历史"),
                                Icon.HISTORY, () -> owner.host.graph(info.ref(), null)), "聚焦此版本  " + info.changeNote()));
            }
        });
        var body = new VBox(12, heading, preview, title, new Separator(),
                field("引用版本", actual), field("当前版本", latest), field("状态", state), stepLink,
                new Separator(), links, neighbors, focus, actions, information, past);
        body.getStyleClass().add("inspector");
        body.setFillWidth(true);
        setContent(body);
        setDisable(true);
    }

    private static HBox field(String name, Label value) {
        var key = new Label(name);
        key.setMinWidth(Region.USE_PREF_SIZE);
        return Ui.row(6, key, Ui.spacer(), value);
    }

    private void asset() {
        var target = owner.labels.get(owner.selected).kind() == Kind.PAGE ? View.PAGE : View.EDIT;
        if (owner.host.registered(target)) {
            owner.open(target, owner.selected);
            return;
        }
        if (!information.getText().isEmpty()) {
            detail.invalidate();
            information.setText("");
            return;
        }
        information.setText("正在读取资产…");
        detail.start(q -> owner.runtime.queries().detail(q, owner.selected), data -> {
            var info = data.info();
            String summary = "V" + info.versionNumber() + "  ·  " + data.effective().size() + " 处引用  ·  "
                    + data.corrections().size() + " 次更正";
            String excerpt = switch (data.content()) {
                case TextContent text -> text.text();
                case NovelContent novel -> novel.source();
                default -> info.changeNote();
            };
            if (excerpt != null && !excerpt.isEmpty()) {
                int end = Math.min(240, excerpt.length());
                if (Character.isHighSurrogate(excerpt.charAt(end - 1))) end--;
                summary += "\n" + excerpt.substring(0, end) + (end < excerpt.length() ? "…" : "");
            }
            information.setText(summary);
            Platform.runLater(() -> setVvalue(1));
        }, code -> information.setText(Feedback.describe(code)));
    }

    private void browse() {
        if (owner.host.registered(View.HISTORY)) {
            owner.open(View.HISTORY, owner.selected);
            return;
        }
        past.setVisible(!past.isVisible());
        if (past.isVisible()) {
            history(true);
            Platform.runLater(() -> setVvalue(1));
        }
    }

    private void history(boolean reset) {
        if (reset) { history.getItems().clear(); more.setVisible(true); }
        versions.read(reset, window -> owner.runtime.queries().versions(window, owner.selected.asset(), Purpose.TRACE),
                items -> Set.of(), (batch, ignored) -> {
                    history.getItems().addAll(batch.items());
                    more.setVisible(versions.more());
                }, error -> owner.status.setText(Feedback.describe(error)));
    }

    void plan(Ref ref) {
        stepRead.invalidate();
        stepLink.setVisible(false);
        var id = owner.planId;
        if (id == null) return;
        stepRead.start(q -> owner.runtime.plans().get(q, id), value -> {
            if (!ref.equals(owner.selected) || !id.equals(owner.planId)) return;
            value.ordered().stream().filter(s -> ref.equals(s.spec().base()) || ref.equals(s.result()))
                    .findFirst().ifPresent(step -> {
                        stepLink.setText(PlanTab.work(step.spec().work()) + " · " + PlanTab.state(step.state()));
                        stepLink.setOnAction(e -> owner.host.open(EvidenceViews.plan(owner.session, id, step.spec().id())));
                        stepLink.setVisible(true);
                    });
        }, code -> owner.status.setText("计划状态读取失败。" + Feedback.describe(code)));
    }

    void select(Ref ref, GraphQuery.Node node) {
        clear();
        plan(ref);
        var data = node.caption();
        kind.setText(EvidenceViews.kind(data.kind()));
        title.setText(data.name());
        title.setGraphic(Icon.kind(data.kind()).node(18));
        title.setGraphicTextGap(8);
        title.setTooltip(new Tooltip(data.name() + "\n" + ref.asset().value()));
        actual.setText("V" + data.number());
        actual.setTooltip(new Tooltip(ref.version().value().toString()));
        latest.setText(data.current() ? actual.getText() : "查询中…");
        if (!data.current()) current.start(q -> owner.runtime.queries().summary(q, ref.asset()),
                summary -> latest.setText("V" + summary.currentVersionNumber()),
                error -> latest.setText(Feedback.describe(error)));
        state.setText(GraphCanvas.state(node).replace("启用 · ", "").replace("当前版本 · ", ""));
        state.getStyleClass().removeAll("warning", "danger", "success");
        if (!data.active()) state.getStyleClass().add("danger");
        else if (node.direct() || node.indirect() || !data.current()) state.getStyleClass().add("warning");
        else if (node.reviewed()) state.getStyleClass().add("success");
        preview.setVisible(GraphStrip.hasImage(data.kind()));
        if (preview.isVisible()) preview.show(owner.session, ref);
        expand.setDisable(!owner.expandable(node));
        collapse.setDisable(owner.collapsed(ref));
        var links = neighbors.getItems();
        links.setAll(owner.scene.edges().stream().filter(e -> e.output().equals(ref) || e.link().input().equals(ref))
                .sorted(Comparator.comparingDouble((Edge e) -> owner.geometry.positions().get(other(e)).x())
                        .thenComparingDouble(e -> owner.geometry.positions().get(other(e)).y())
                        .thenComparing(e -> e.link().position())).toList());
        count.setText(String.valueOf(links.size()));
        neighbors.setPrefHeight(Math.clamp(links.size(), 1, 4) * 44 + 2);
        neighbors.refresh();
        setVvalue(0);
    }

    private Ref other(Edge edge) {
        return edge.output().equals(owner.selected) ? edge.link().input() : edge.output();
    }

    private void locate(Edge edge) {
        if (edge == null || !owner.ready()) return;
        Ref ref = other(edge);
        owner.select(ref, false);
        owner.canvas.center(ref);
    }

    private final class Neighbor extends ListCell<Edge> {
        Neighbor() { setOnMouseClicked(e -> locate(getItem())); }
        @Override protected void updateItem(Edge edge, boolean empty) {
            super.updateItem(edge, empty);
            if (empty || edge == null) { setGraphic(null); setTooltip(null); return; }
            var ref = other(edge);
            var info = owner.labels.get(ref);
            if (info == null) { setGraphic(null); return; }
            var name = new Label(info.name());
            name.setMinWidth(0);
            var relation = (edge.output().equals(owner.selected) ? "上游" : "下游")
                    + "  ·  " + EvidenceViews.position(edge.link().position());
            var row = Ui.row(8, owner.icon(ref).node(), new VBox(2, name, Ui.label(relation, "muted")),
                    Ui.spacer(), Ui.label("V" + info.number(), "muted"));
            row.prefWidthProperty().bind(neighbors.widthProperty().subtract(32));
            setTooltip(new Tooltip(owner.name(ref) + "  " + relation));
            setAccessibleText(getTooltip().getText());
            setGraphic(row);
        }
    }

    void clear() {
        stepRead.invalidate();
        stepLink.setVisible(false);
        current.invalidate();
        detail.invalidate();
        information.setText("");
        versions.clear();
        past.setVisible(false);
        history.getItems().clear();
        neighbors.getItems().clear();
        preview.clear();
    }
}
