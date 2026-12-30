package org.panelweft.app;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.StringConverter;
import org.panelweft.api.*;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;

import static org.panelweft.app.EvidenceTab.*;

/** Edit a copy of the entire verified list. Never substitute a new current version on refresh. */
final class CorrectionPane extends VBox {
    private final TraceTab owner;
    private final Detail detail;
    private final ListView<Link> links = new ListView<>();
    private final TextField position = new TextField();
    private final ComboBox<Use> use = new ComboBox<>();
    private final ComboBox<Summary> assets = new ComboBox<>();
    private final ComboBox<VersionInfo> versions = new ComboBox<>();
    private final Label hint = new Label();
    private final Button moreAssets = new Button("更多资产");
    private final Button moreVersions = new Button("更多版本");
    private final EvidencePages<Summary> assetPages;
    private final EvidencePages<VersionInfo> versionPages;
    private Filter applied;
    private boolean closed;

    CorrectionPane(TraceTab owner, Detail detail) {
        super(12);
        this.owner = owner;
        this.detail = detail;
        assetPages = new EvidencePages<>(owner, moreAssets::setDisable);
        versionPages = new EvidencePages<>(owner, moreVersions::setDisable);
        disableProperty().bind(owner.deliveryBusyProperty());
        getStyleClass().add("correction");
        var title = Ui.label("更正引用记录", "tool-title");
        title.setGraphic(Icon.EDIT.node());
        var scope = Ui.label("只修改引用记录，保留成稿内容和原始登记。", "muted");
        scope.setWrapText(true);

        links.getItems().setAll(detail.effective());
        links.setPlaceholder(Ui.label("尚未登记引用", "muted"));
        links.setPrefHeight(194);
        links.setMinHeight(100);
        links.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Link link, boolean empty) {
                super.updateItem(link, empty);
                setText(null);
                if (empty || link == null) {
                    setGraphic(null);
                    setTooltip(null);
                    return;
                }
                var position = EvidenceViews.position(link.position());
                var row = Ui.row(8, owner.asset(link.input()), Ui.spacer(), Ui.label(usage(link.use()), "muted"),
                        Ui.label(position, "edge-position"));
                setGraphic(fitRow(links, row));
                setTooltip(new Tooltip(owner.name(link.input()) + "  /  " + usage(link.use()) + "  /  " + position));
            }
        });
        var remove = flat("移除误记", Icon.TRASH,
                () -> links.getItems().remove(links.getSelectionModel().getSelectedItem()));
        remove.disableProperty().bind(links.getSelectionModel().selectedItemProperty().isNull());
        var original = Ui.label("原登记 " + detail.original().size() + " 项", "muted");
        var current = new VBox(8, Ui.row(8, Ui.label("拟生效的引用", "section"), original, Ui.spacer(), remove), links);
        current.setMinWidth(0);
        VBox.setVgrow(links, Priority.ALWAYS);

        var find = new TextField();
        find.setPromptText("输入资产名称");
        find.setAccessibleText("搜索引用资产");
        find.setOnAction(e -> search(find.getText()));
        HBox.setHgrow(find, Priority.ALWAYS);
        find.setMinWidth(0);
        assets.setMaxWidth(Double.MAX_VALUE);
        assets.setPromptText("选择引用资产");
        assets.setAccessibleText("引用资产");
        assets.setConverter(text(s -> s.name() + " · " + EvidenceViews.kind(s.kind())));
        assets.valueProperty().addListener((p, before, next) -> versions(true));
        versions.setMaxWidth(Double.MAX_VALUE);
        versions.setPromptText("选择确切的引用版本");
        versions.setAccessibleText("引用版本");
        versions.setConverter(text(v -> "V" + v.versionNumber() + (v.current().equals(v.ref()) ? " · 当前" : "")));
        use.getItems().addAll(Use.CHARACTER, Use.SCENE, Use.PROP, Use.SOURCE, Use.SCRIPT, Use.REFERENCE_IMAGE, Use.MATERIAL);
        use.setConverter(text(EvidenceTab::usage));
        use.setPromptText("用途");
        use.setAccessibleText("引用用途");
        use.setPrefWidth(112);
        position.setPromptText("引用位置");
        position.setAccessibleText("引用位置");
        position.setMinWidth(0);
        HBox.setHgrow(position, Priority.ALWAYS);
        var add = Ui.button("加入列表", Icon.PLUS, this::add);
        var form = new VBox(8, Ui.label("补录引用", "section"),
                Ui.row(6, find, Ui.icon(Icon.SEARCH, "搜索资产", () -> search(find.getText()))),
                selector(assets, moreAssets, () -> assets(false)),
                selector(versions, moreVersions, () -> versions(false)),
                Ui.row(6, use, position), Ui.row(6, Ui.spacer(), add));
        form.getStyleClass().add("correction-form");
        form.setMinWidth(0);

        var grid = new GridPane();
        grid.getChildren().addAll(current, form);
        grid.setVgap(12);
        grid.setHgap(16);
        GridPane.setVgrow(current, Priority.ALWAYS);
        grid.widthProperty().addListener((p, before, after) -> {
            boolean stack = after.doubleValue() < 690;
            if ((grid.getColumnConstraints().size() == 1) == stack && !grid.getColumnConstraints().isEmpty()) return;
            var left = new ColumnConstraints();
            left.setPercentWidth(stack ? 100 : 54);
            grid.getColumnConstraints().setAll(left);
            if (!stack) {
                var right = new ColumnConstraints();
                right.setPercentWidth(46);
                grid.getColumnConstraints().add(right);
            }
            GridPane.setConstraints(form, stack ? 0 : 1, stack ? 1 : 0);
            GridPane.setVgrow(current, Priority.ALWAYS);
        });
        VBox.setVgrow(grid, Priority.ALWAYS);

        hint.setWrapText(true);
        hint.getStyleClass().add("muted");
        var reason = new TextField();
        reason.setPromptText("说明本次更正的依据");
        reason.setAccessibleText("更正理由，必填");
        var submit = Ui.button("确认更正", Icon.CHECK, () -> submit(reason.getText()));
        submit.getStyleClass().add("primary");
        var footer = Ui.row(8, hint, Ui.spacer(), button("取消", this::finish), submit);
        getChildren().addAll(Ui.row(12, title, Ui.spacer(), Ui.label("引用修订 " + detail.linkRevision(), "muted")),
                scope, grid, new Separator(), Ui.label("更正理由（必填）", "section"), reason, footer);
        var originals = detail.effective().stream().map(Link::input).collect(Collectors.toSet());
        if (!originals.isEmpty()) resolve(originals);
        search("");
    }

    private static <T> StringConverter<T> text(java.util.function.Function<T, String> format) {
        return new StringConverter<>() {
            @Override public String toString(T item) { return item == null ? "" : format.apply(item); }
            @Override public T fromString(String ignored) { throw new UnsupportedOperationException(); }
        };
    }

    private static HBox selector(ComboBox<?> choices, Button more, Runnable next) {
        HBox.setHgrow(choices, Priority.ALWAYS);
        choices.setMinWidth(0);
        more.setVisible(false);
        more.managedProperty().bind(more.visibleProperty());
        more.setOnAction(e -> next.run());
        return Ui.row(6, choices, more);
    }

    private void search(String term) {
        applied = new Filter(null, term.strip(), Purpose.TRACE, true);
        assets(true);
    }

    private void assets(boolean reset) {
        load(reset, assetPages, assets, moreAssets, "资产", page -> owner.runtime.queries().search(page, applied));
    }

    private void versions(boolean reset) {
        var asset = assets.getValue();
        if (asset == null) {
            versionPages.clear();
            versions.setValue(null);
            versions.getItems().clear();
            moreVersions.setVisible(false);
            return;
        }
        load(reset, versionPages, versions, moreVersions, "版本",
                page -> owner.runtime.queries().versions(page, asset.id(), Purpose.TRACE));
    }

    private <T> void load(boolean reset, EvidencePages<T> pages, ComboBox<T> box, Button more, String label,
                          Function<Window, CompletionStage<Result<Batch<T>>>> fetch) {
        reset |= pages.stale();
        if (reset) {
            box.setValue(null);
            box.getItems().clear();
            more.setVisible(false);
        }
        hint.setText("正在读取" + label + "…");
        pages.read(reset, fetch, rows -> Set.of(), (batch, ignored) -> {
            if (closed || !owner.alive()) return;
            box.getItems().addAll(batch.items());
            more.setText("更多" + label);
            more.setVisible(pages.more());
            if (!owner.deliveryBusy()) hint.setText(box.getItems().isEmpty() ? "没有匹配的" + label
                    : "已载入 " + box.getItems().size() + " 项" + label);
        }, code -> {
            if (closed || !owner.alive()) return;
            if (pages.stale()) {
                box.setValue(null);
                box.getItems().clear();
            }
            more.setText(pages.stale() ? "重载" + label : "重试");
            more.setVisible(true);
            if (!owner.deliveryBusy()) hint.setText(Feedback.describe(code));
        });
    }

    private void finish() {
        dispose();
        owner.finishCorrection();
    }

    void dispose() {
        closed = true;
        versionPages.clear();
        assetPages.clear();
        disableProperty().unbind();
    }

    private void add() {
        var selected = versions.getValue();
        var summary = assets.getValue();
        if (selected == null || summary == null || use.getValue() == null || position.getText().isBlank()
                || !summary.id().equals(selected.ref().asset())) {
            hint.setText("请选择输入版本、用途和位置");
            return;
        }
        if (!selected.ability().selectable()) {
            hint.setText("该版本已停用或内容不可用，请选择其他版本");
            return;
        }
        var input = selected.ref();
        links.getItems().add(new Link(input, use.getValue(), position.getText().strip(), null, null, null));
        resolve(Set.of(input));
        position.clear();
        hint.setText("已加入列表，确认更正后生效");
    }

    private void resolve(Set<Ref> inputs) {
        owner.runtime.display().captions(owner.query(), inputs).thenAcceptAsync(result -> {
            if (closed || !owner.alive() || result.status() != Status.OK) return;
            owner.labels.putAll(result.value());
            links.refresh();
        }, Platform::runLater);
    }

    private void submit(String reason) {
        if (reason.isBlank()) {
            hint.setText("请填写核实原因");
            return;
        }
        var proposed = List.copyOf(links.getItems());
        boolean accepted = owner.commit(Action.CORRECT, w -> owner.runtime.dependencies().correct(w,
                owner.exact, detail.linkRevision(), proposed, reason), result -> {
            if (result.status() == Status.OK) finish();
            else {
                var problem = result.problem();
                hint.setText(problem.cycle().isEmpty() ? Feedback.describe(problem.code())
                        : "引用成环 " + problem.cycle().stream().map(owner::name).collect(Collectors.joining(" → ")));
            }
        });
        if (!accepted) hint.setText(owner.deliveryBusy() ? "请先完成上次提交的核对和交付" : "项目会话已失效");
    }
}
