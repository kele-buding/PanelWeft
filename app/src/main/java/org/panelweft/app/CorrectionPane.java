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
        super(8);
        this.owner = owner;
        this.detail = detail;
        assetPages = new EvidencePages<>(owner, moreAssets::setDisable);
        versionPages = new EvidencePages<>(owner, moreVersions::setDisable);
        disableProperty().bind(owner.deliveryBusyProperty());
        getStyleClass().add("correction");
        setPrefWidth(320);
        links.setPrefHeight(142);
        links.getItems().setAll(detail.effective());
        links.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Link link, boolean empty) {
                super.updateItem(link, empty);
                setText(empty ? null : link.position() + " · " + owner.name(link.input()));
            }
        });
        var find = new TextField();
        find.setPromptText("输入名称，回车检索");
        find.setOnAction(e -> search(find.getText()));
        assets.setMaxWidth(Double.MAX_VALUE);
        assets.setPromptText("选择实际输入");
        assets.setConverter(text(s -> s.name() + " · " + EvidenceViews.kind(s.kind())));
        assets.valueProperty().addListener((p, before, next) -> versions(true));
        versions.setMaxWidth(Double.MAX_VALUE);
        versions.setPromptText("选择具体版号");
        versions.setConverter(text(v -> "V" + v.versionNumber() + (v.current().equals(v.ref()) ? " · 当前" : "")));
        use.getItems().addAll(Use.CHARACTER, Use.SCENE, Use.PROP, Use.SOURCE, Use.SCRIPT, Use.REFERENCE_IMAGE, Use.MATERIAL);
        use.setConverter(text(u -> switch (u) {
            case SOURCE -> "出处"; case SCRIPT -> "脚本"; case CHARACTER -> "角色";
            case SCENE -> "场景"; case PROP -> "道具"; case REFERENCE_IMAGE -> "参考图";
            case MATERIAL -> "材料"; case PANEL -> "格位";
        }));
        use.setPromptText("用途");
        position.setPromptText("引用位置");
        hint.setWrapText(true);
        var reason = new TextField();
        reason.setPromptText("必填 · 核实原因");
        getChildren().addAll(StartViews.label("核实引用   ·   不改变成稿", "tool-title"),
                StartViews.label("原登记 " + detail.original().size() + " 条，以下为拟生效的完整列表", "muted"),
                links, button("移除选中的误记", () -> links.getItems().remove(links.getSelectionModel().getSelectedItem())),
                find, selector(assets, moreAssets, () -> assets(false)),
                selector(versions, moreVersions, () -> versions(false)),
                new HBox(6, use, position), button("加入列表", this::add),
                reason, new HBox(6, button("确认更正", () -> submit(reason.getText())), button("取消", this::finish)),
                hint);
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
        return new HBox(6, choices, more);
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
        closed = true;
        versionPages.clear();
        assetPages.clear();
        disableProperty().unbind();
        owner.finishCorrection();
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
        owner.runtime.display().captions(owner.query(), Set.of(input)).thenAcceptAsync(result -> {
            if (closed || !owner.alive() || result.status() != Status.OK) return;
            owner.labels.putAll(result.value());
            links.refresh();
        }, Platform::runLater);
        links.getItems().add(new Link(input, use.getValue(), position.getText().strip(), null, null, null));
        position.clear();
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
