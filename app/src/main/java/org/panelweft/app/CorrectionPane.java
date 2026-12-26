package org.panelweft.app;

import java.util.*;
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
    private long search;
    private long version;
    private boolean pending;

    CorrectionPane(TraceTab owner, Detail detail) {
        super(8);
        this.owner = owner;
        this.detail = detail;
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
        assets.setOnAction(e -> versions(assets.getValue()));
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
                find, assets, versions, new HBox(6, use, position), button("加入列表", this::add),
                reason, new HBox(6, button("确认更正", () -> submit(reason.getText())), button("取消", () -> {
                    if (!pending) owner.finishCorrection();
                })), hint);
        search("");
    }

    private static <T> StringConverter<T> text(java.util.function.Function<T, String> format) {
        return new StringConverter<>() {
            @Override public String toString(T item) { return item == null ? "" : format.apply(item); }
            @Override public T fromString(String ignored) { throw new UnsupportedOperationException(); }
        };
    }

    private void search(String term) {
        long request = ++search;
        owner.runtime.queries().search(owner.first(), new Filter(null, term, Purpose.TRACE, true))
                .thenAcceptAsync(result -> {
                    if (!owner.alive() || request != search) return;
                    assets.getItems().clear();
                    versions.getItems().clear();
                    if (result.status() == Status.OK) {
                        assets.getItems().addAll(result.value().items());
                        hint.setText(result.value().nextOffset() == null ? "" : "仅显示前 40 项，请缩小检索范围");
                    } else hint.setText(Feedback.describe(result.problem().code()));
                }, Platform::runLater);
    }

    private void versions(Summary asset) {
        long ticket = ++version;
        versions.getItems().clear();
        if (asset == null) return;
        owner.runtime.queries().versions(owner.first(), asset.id(), Purpose.TRACE).thenAcceptAsync(result -> {
            if (!owner.alive() || ticket != version) return;
            if (result.status() == Status.OK) {
                versions.getItems().setAll(result.value().items());
                hint.setText(result.value().nextOffset() == null ? "" : "仅列最近 40 个版本");
            } else hint.setText(Feedback.describe(result.problem().code()));
        }, Platform::runLater);
    }

    private void add() {
        var selected = versions.getValue();
        var summary = assets.getValue();
        if (selected == null || summary == null || use.getValue() == null || position.getText().isBlank()
                || !summary.id().equals(selected.ref().asset())) {
            hint.setText("请选择输入版本、用途和位置");
            return;
        }
        var input = selected.ref();
        owner.runtime.display().captions(owner.query(), Set.of(input)).thenAcceptAsync(result -> {
            if (!owner.alive() || result.status() != Status.OK) return;
            owner.labels.putAll(result.value());
            links.refresh();
        }, Platform::runLater);
        links.getItems().add(new Link(input, use.getValue(), position.getText().strip(), null, null, null));
        position.clear();
    }

    private void submit(String reason) {
        if (pending || reason.isBlank()) {
            hint.setText("请填写核实原因");
            return;
        }
        var proposed = List.copyOf(links.getItems());
        pending = true;
        setDisable(true);
        owner.commit(Action.CORRECT, w -> owner.runtime.dependencies().correct(w,
                owner.exact, detail.linkRevision(), proposed, reason), result -> {
            pending = false;
            setDisable(false);
            if (result.status() == Status.OK) owner.finishCorrection();
            else {
                var problem = result.problem();
                hint.setText(problem.cycle().isEmpty() ? Feedback.describe(problem.code())
                        : "引用成环 " + problem.cycle().stream().map(owner::name).collect(Collectors.joining(" → ")));
            }
        });
    }
}
