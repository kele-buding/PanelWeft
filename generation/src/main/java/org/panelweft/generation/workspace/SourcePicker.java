package org.panelweft.generation.workspace;

import java.util.List;
import java.util.function.Consumer;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.panelweft.api.*;
import org.panelweft.generation.page.PageBatches;
import org.panelweft.ui.*;

final class SourcePicker extends VBox {
    private final GenerationWorkspace studio;
    private final ComboBox<Summary> asset = new ComboBox<>();
    private final ComboBox<VersionInfo> version = new ComboBox<>();
    private final TextField search = new TextField();
    private final Button select;
    private final Label hint = StudioTab.wrap("");
    private final Kind kind;
    private int scan;
    private int detail;
    private boolean closed;
    private final Runnable unsubscribe;
    private Ref retained;

    SourcePicker(GenerationWorkspace studio, Kind kind, String label, Consumer<VersionInfo> chosen) {
        super(6);
        this.studio = studio;
        this.kind = kind;
        select = Ui.button(label, Icon.ARROW, () -> {
            var current = version.getValue();
            if (!closed && current != null && asset.getValue() != null
                    && current.ref().asset().equals(asset.getValue().id())) chosen.accept(current);
        });
        unsubscribe = studio.onSources(this::refresh);
        setMinWidth(0);
        search.setMinWidth(0);
        asset.setMinWidth(0);
        version.setMinWidth(0);
        search.setPromptText("按名称查找");
        search.setOnAction(event -> load());
        asset.setMaxWidth(Double.MAX_VALUE);
        version.setMaxWidth(Double.MAX_VALUE);
        asset.setConverter(new StringConverter<>() {
            public String toString(Summary row) { return row == null ? "" : row.name(); }
            public Summary fromString(String text) { return null; }
        });
        version.setConverter(new StringConverter<>() {
            public String toString(VersionInfo row) {
                return row == null ? "" : "V" + row.versionNumber()
                        + (row.current().equals(row.ref()) ? " · 当前" : " · 历史")
                        + (row.ability().selectable() ? "" : " · 不可用");
            }
            public VersionInfo fromString(String text) { return null; }
        });
        asset.valueProperty().addListener((o, prev, next) -> versions(next));
        select.setDisable(true);
        version.valueProperty().addListener((o, prev, next) ->
                select.setDisable(next == null || !next.ability().selectable() || !next.ability().readable()));
        var line = Ui.row(4, search, Ui.icon(Icon.SEARCH, "查找", this::load));
        javafx.scene.layout.HBox.setHgrow(search, javafx.scene.layout.Priority.ALWAYS);
        getChildren().addAll(line, asset, version, select, hint);
        load();
    }

    void close() {
        closed = true;
        unsubscribe.run();
        ++scan;
        ++detail;
    }

    void refresh() {
        if (version.getValue() != null) retained = version.getValue().ref();
        load(true);
    }

    private void load() { load(false); }

    private void load(boolean refresh) {
        if (closed) return;
        if (!refresh) retained = null;
        int stamp = ++scan;
        hint.setText("正在读取…");
        asset.setValue(null);
        asset.getItems().clear();
        var filter = new Filter(kind, search.getText(), Purpose.GENERATE, false);
        PageBatches.collect(studio.session, window -> studio.assets.search(window, filter), "资产读取失败")
                .thenAcceptAsync(result -> {
                    if (stamp != scan) return;
                    if (result.status() != Status.OK) { hint.setText(result.problem().message()); return; }
                    asset.getItems().setAll(result.value());
                    hint.setText(result.value().isEmpty() ? "没有匹配的可用资产" : "");
                    if (retained == null) asset.getSelectionModel().selectFirst();
                    else {
                        var row = result.value().stream().filter(r -> r.id().equals(retained.asset())).findFirst();
                        row.ifPresentOrElse(asset::setValue, () -> hint.setText("原选择已不可用，请重新选择"));
                    }
                }, studio::runLater);
    }

    private void versions(Summary selected) {
        if (closed) return;
        int stamp = ++detail;
        version.setValue(null);
        version.getItems().clear();
        if (selected == null) return;
        var wanted = retained != null && selected.id().equals(retained.asset()) ? retained : selected.current();
        retained = wanted;
        PageBatches.collect(studio.session,
                window -> studio.assets.versions(window, selected.id(), Purpose.GENERATE), "版本读取失败")
                .thenAcceptAsync(result -> {
                    if (stamp != detail || !selected.equals(asset.getValue())) return;
                    if (result.status() != Status.OK) { hint.setText(result.problem().message()); return; }
                    List<VersionInfo> rows = result.value();
                    version.getItems().setAll(rows);
                    rows.stream().filter(v -> v.ref().equals(wanted)).findFirst().ifPresent(version::setValue);
                    hint.setText(select.isDisabled() ? "请选择可用的具体版本" : "");
                }, studio::runLater);
    }
}
