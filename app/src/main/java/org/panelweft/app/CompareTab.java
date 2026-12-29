package org.panelweft.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import org.panelweft.api.*;
import org.panelweft.app.VersionDiff.Row;
import org.panelweft.core.Results;
import org.panelweft.ui.*;

final class CompareTab extends VersionTab {
    private final EvidenceRead comparison = reader();
    private final ListView<Row> rows = new ListView<>();
    private final List<Integer> changes = new ArrayList<>();
    private final Label count = text("", "muted");
    private final HBox headers = line();
    private final Button previous = Ui.icon(Icon.UP, "上一处差异", () -> jump(-1));
    private final Button next = Ui.icon(Icon.DOWN, "下一处差异", () -> jump(1));
    private final Ref right;
    private VersionImages images;
    private int current;

    static Location at(Session session, Ref left, Ref right) {
        return new Location(View.COMPARE, session, left.asset(), left, right, null,
                null, null, null, null, null, null);
    }

    CompareTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        super(runtime, host, target);
        right = Objects.requireNonNull(target.compareWith());
        var swap = flat("交换左右", Icon.REDO, () -> host.open(at(session, right, exact)));
        var history = flat("选择版本", Icon.HISTORY, () -> open(View.HISTORY, exact));
        var identity = line(heading, Ui.spacer(), count, previous, next, swap, history,
                Ui.icon(Icon.REFRESH, "重新读取两版", () -> { host.thumbnails().invalidateCache(); refresh(); }));
        compact(730, swap, history);
        identity.getStyleClass().add("evidence-identity");
        headers.getStyleClass().add("version-headers");
        root.setTop(new VBox(identity, headers));
        rows.setId("comparison-rows");
        rows.setMinSize(0, 100);
        rows.getStyleClass().add("comparison");
        rows.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Row row, boolean empty) {
                super.updateItem(row, empty);
                setText(null);
                setGraphic(empty || row == null ? null : renderRow(row));
            }
        });
    }

    private HBox renderRow(Row row) {
        Label label = text(row.field() + (row.changed() ? "\n" + row.state() : ""),
                row.changed() ? "accent" : "muted");
        label.setTooltip(new Tooltip(label.getText()));
        label.setAlignment(Pos.CENTER);
        label.setMinWidth(96);
        label.setMaxWidth(96);
        var item = fitRow(rows, line(side(row.left(), row.right(), "before", row.changed()), label,
                side(row.right(), row.left(), "after", row.changed())));
        item.setAlignment(Pos.CENTER);
        return item;
    }

    private static Text span(String value, boolean mark) {
        var text = new Text(value);
        text.getStyleClass().add(mark ? "highlight" : "context");
        return text;
    }

    private static String display(String value, String other) {
        if (value == null) return "—";
        if (value.isEmpty()) return "（空）";
        String stripped = value.replaceFirst("[\\r\\n]+$", "");
        if (other == null || value.equals(other)) return stripped.isEmpty() ? "（空行）" : stripped;
        if (!value.substring(stripped.length()).equals(other.substring(other.replaceFirst("[\\r\\n]+$", "").length())))
            return value.replace("\r", "␍").replace("\n", "␊");
        return stripped;
    }

    private static Node side(String value, String other, String tone, boolean changed) {
        var original = display(value, other);
        var range = VersionDiff.highlight(original, display(other, value));
        var flow = new TextFlow(span(original.substring(0, range.start()), false),
                span(original.substring(range.start(), range.end()), changed && value != null),
                span(original.substring(range.end()), false));
        flow.getStyleClass().add("comparison-side");
        if (changed && value != null) flow.getStyleClass().add(tone);
        flow.setPrefWidth(1);
        flow.setMinWidth(0);
        HBox.setHgrow(flow, Priority.ALWAYS);
        return flow;
    }

    private Node header(Detail detail, String side) {
        var info = detail.info();
        var version = Ui.badge(side + "  " + version(info) + (info.ref().equals(info.current()) ? "" : " · 历史"),
                info.ref().equals(info.current()) ? "accent" : "muted");
        var identity = text(detail.name(), "tool-title");
        identity.setTooltip(new Tooltip(detail.name()));
        String state = switch (detail.content()) {
            case ImageContent ignored -> "";
            case PageLayout ignored -> "  ·  版式" + access(info.content());
            default -> "  ·  " + access(info.content());
        };
        var meta = text(TIME.format(info.saved()) + "  ·  " + origin(info) + state, "muted");
        var history = Ui.icon(Icon.HISTORY, "查看" + side + "当时依据", () -> open(View.HISTORY, info.ref()));
        var column = new VBox(4, line(version, identity, Ui.spacer(), history), meta);
        column.setPrefWidth(1);
        column.setMinWidth(0);
        HBox.setHgrow(column, Priority.ALWAYS);
        return column;
    }

    private void jump(int direction) {
        if (changes.isEmpty()) return;
        current = Math.floorMod(current < 0 ? (direction > 0 ? 0 : -1) : current + direction, changes.size());
        int row = changes.get(current);
        rows.getSelectionModel().select(row);
        rows.scrollTo(row);
        count.setText("差异 " + (current + 1) + " / " + changes.size());
    }

    private record Model(Diff diff, long total, List<Row> rows, List<Integer> changed) {}

    private CompletionStage<Result<Model>> load(Query request) {
        return runtime.versions().compare(request, exact, right).thenComposeAsync(result -> {
            if (result.status() != Status.OK)
                return CompletableFuture.completedFuture(Results.fail(result.problem().code()));
            var diff = result.value();
            var refs = VersionDiff.related(diff.left());
            refs.addAll(VersionDiff.related(diff.right()));
            return runtime.display().captions(query(), refs).thenCombineAsync(runtime.queries().summary(query(), asset),
                    (names, summary) -> {
                if (names.status() != Status.OK) return Results.fail(names.problem().code());
                if (summary.status() != Status.OK) return Results.fail(summary.problem().code());
                if (!summary.value().current().equals(diff.left().info().current())
                        || !summary.value().current().equals(diff.right().info().current())) return Results.fail(Code.STALE_QUERY);
                Function<Ref, String> label = ref -> caption(names.value(), ref);
                var data = VersionDiff.content(diff, label);
                var links = VersionDiff.links(diff.removed(), diff.added(), label);
                data.add(new Row("核实引用", "修订 " + diff.left().linkRevision(), "修订 " + diff.right().linkRevision(), ""));
                data.addAll(links);
                var indices = new ArrayList<Integer>();
                for (int i = 0; i < data.size(); i++) if (data.get(i).changed()) indices.add(i);
                return Results.ok(new Model(diff, summary.value().versionCount(), data, indices));
            });
        });
    }

    @Override void refresh() {
        clear();
        status.setText("正在读取两个版本…");
        heading.setText("版本比较");
        rows.setPlaceholder(text("等待版本快照", "muted"));
        root.setCenter(rows);
        comparison.start(this::load, model -> {
            var diff = model.diff();
            host.title(this, diff.right().name() + "  V" + diff.left().info().versionNumber()
                    + " → V" + diff.right().info().versionNumber());
            heading.setText(diff.right().name() + "   当前 " + diff.right().info().currentVersionNumber() + "/" + model.total());
            heading.setGraphic(Icon.kind(diff.left().kind()).node());
            headers.getChildren().setAll(header(diff.left(), "左"), Icon.ARROW.node(), header(diff.right(), "右"));
            rows.getItems().setAll(model.rows());
            changes.addAll(model.changed());
            next.setDisable(changes.isEmpty());
            previous.setDisable(changes.isEmpty());
            count.setText(changes.isEmpty() ? "无差异" : changes.size() + " 处差异");
            if (diff.left().content() instanceof ImageContent || diff.left().content() instanceof PageLayout) {
                root.setCenter(null);
                images = new VersionImages(this, diff);
                var split = new SplitPane(images, rows);
                split.setOrientation(Orientation.VERTICAL);
                split.setDividerPositions(.60);
                root.setCenter(split);
            }
            status.setText("从左向右对照  ·  核实引用按有效修订比较，原始引用与更正记录见各版历史");
        }, this::failed);
    }

    private void clear() {
        comparison.invalidate();
        if (images != null) images.close();
        images = null;
        if (root.getCenter() instanceof SplitPane split) split.getItems().clear();
        root.setCenter(null);
        rows.getItems().clear();
        headers.getChildren().clear();
        changes.clear();
        count.setText("");
        current = -1;
        previous.setDisable(true);
        next.setDisable(true);
    }

    @Override public void deactivate() {
        super.deactivate();
        clear();
    }
}
