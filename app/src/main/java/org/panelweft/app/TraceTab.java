package org.panelweft.app;

import java.util.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

final class TraceTab extends EvidenceTab {
    private final TableView<Trace> paths = new TableView<>();
    private final Label facts = StartViews.label("", "muted");
    private final Label selected = new Label();
    private final Button more = button("更多路径", () -> read(false));
    private final Button correct = button("更正误记…", this::correct);
    private final Button locate = button("追溯所选端点", this::locate);
    private final HBox actions = new HBox(8);
    private Direction direction = Direction.INPUTS;
    private final EvidenceRead details = new EvidenceRead(session, runtime::session, Platform::runLater);
    private final EvidencePages<Trace> pages = new EvidencePages<>(this, more::setDisable);
    private String detailStatus = "";
    private String pathStatus = "";
    private Detail detail;
    private CorrectionPane editor;

    TraceTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        super(runtime, host, target);
        var upstream = new ToggleButton("上游来源");
        var downstream = new ToggleButton("下游使用");
        var directions = new ToggleGroup();
        directions.getToggles().addAll(upstream, downstream);
        directions.selectToggle(upstream);
        directions.selectedToggleProperty().addListener((p, previous, next) -> {
            if (next == null) directions.selectToggle(previous);
            else {
                direction = next == upstream ? Direction.INPUTS : Direction.USERS;
                read(true);
            }
        });
        actions.getChildren().addAll(upstream, downstream, button("刷新", this::refresh),
                button("影响与历史", () -> open(View.IMPACT, exact)), correct,
                button("依赖图", () -> host.graph(exact, null)));
        root.setTop(new VBox(10, heading, facts, new FlowPane(6, 6, actions)));
        paths.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        paths.getColumns().add(column("层级", 75, row -> row.path().size() == 1 ? "直接" : "间接"));
        paths.getColumns().add(column("成稿  →  实际输入", 420, row -> path(row, direction)));
        paths.getColumns().add(column("当前输入", 145, row -> name(row.path().getLast().currentInput())));
        paths.getColumns().add(column("状态", 86, row -> row.broken() ? "不可读"
                : row.path().getLast().inUse() ? "在用" : "历史"));
        paths.getSelectionModel().selectedItemProperty().addListener((p, previous, trace) -> {
            locate.setDisable(trace == null);
            selected.setText(trace == null ? "" : path(trace, direction));
        });
        paths.setOnMouseClicked(e -> { if (e.getClickCount() == 2) locate(); });
        selected.setWrapText(true);
        VBox.setVgrow(paths, Priority.ALWAYS);
        root.setCenter(new VBox(10, paths, selected, new HBox(8, locate, more,
                button("打开资产", () -> open(detail != null && detail.kind() == Kind.PAGE ? View.PAGE : View.EDIT, exact)))));
        BorderPane.setMargin(root.getCenter(), new javafx.geometry.Insets(12, 0, 8, 0));
    }

    private void locate() {
        var row = paths.getSelectionModel().getSelectedItem();
        if (row == null) return;
        var last = row.path().getLast();
        open(View.TRACE, direction == Direction.INPUTS ? last.link().input() : last.output());
    }

    @Override void refresh() {
        if (editor != null) return;
        correct.setDisable(true);
        detail = null;
        detailStatus = "正在读取成稿…";
        read(true);
        details.start(query -> runtime.queries().detail(query, exact), result -> {
            detail = result;
            var info = result.info();
            heading.setText(result.name() + "   V" + info.versionNumber() + "   ·   依赖追溯");
            host.title(this, result.name() + " V" + info.versionNumber() + " · 追溯");
            facts.setText(EvidenceViews.kind(result.kind()) + "    /    当前 V" + info.currentVersionNumber()
                    + "    /    引用修订 " + result.linkRevision() + "    /    更正 " + result.corrections().size() + " 次");
            correct.setDisable(result.kind() == Kind.PAGE || result.generation() != null);
            detailStatus = "";
            status();
        }, code -> {
            detailStatus = "成稿详情读取失败。" + Feedback.describe(code);
            facts.setText(detailStatus);
            status();
        });
    }

    private void status() {
        if (!deliveryBusy()) status.setText(detailStatus.isEmpty() ? pathStatus : detailStatus);
    }

    private void read(boolean reset) {
        reset |= pages.stale();
        if (reset) {
            locate.setDisable(true);
            paths.getItems().clear();
            paths.setPlaceholder(new Label("正在追溯…"));
        }
        pathStatus = "正在追溯…";
        status();
        pages.read(reset, window -> runtime.dependencies().trace(window, exact, direction), EvidenceTab::references,
                (batch, names) -> {
                    labels.putAll(names);
                    more.setText("更多路径");
                    paths.setPlaceholder(new Label("无已知引用"));
                    paths.getItems().addAll(batch.items());
                    var focus = location().position() != null ? location().position().name() : location().linkPosition();
                    var selection = paths.getSelectionModel();
                    if (selection.isEmpty()) {
                        paths.getItems().stream().filter(t -> t.path().stream().anyMatch(e ->
                                e.link().position().equals(focus))).findFirst().ifPresentOrElse(selection::select, selection::selectFirst);
                    }
                    locate.setDisable(selection.isEmpty());
                    pathStatus = "已载入 " + paths.getItems().size() + " 条路径" + (pages.more() ? "   ·   还有更多" : "");
                    status();
                }, code -> {
                    more.setText(pages.stale() ? "重新加载路径" : "重试路径");
                    pathStatus = "追溯读取失败。" + Feedback.describe(code);
                    paths.setPlaceholder(new Label(pathStatus));
                    status();
                });
    }

    @Override public void close() {
        details.invalidate();
        pages.clear();
        super.close();
    }

    private void correct() {
        if (detail == null || editor != null || dirty()) return;
        editor = new CorrectionPane(this, detail);
        root.setRight(editor);
    }

    void finishCorrection() {
        root.setRight(null);
        editor = null;
        refresh();
    }

    @Override public boolean dirty() { return super.dirty() || editor != null; }
}
