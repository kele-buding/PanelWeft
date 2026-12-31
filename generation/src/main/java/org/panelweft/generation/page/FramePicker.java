package org.panelweft.generation.page;

import java.util.Optional;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

import org.panelweft.api.Access;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.VersionInfo;
import org.panelweft.ui.Ui;

/** Search only metadata. A version is selected explicitly, never via a later current pointer. */
final class FramePicker {
    private final Dialog<Ref> dialog = new Dialog<>();
    private final ListView<Frame> results = new ListView<>();
    private final ComboBox<Version> versions = new ComboBox<>();
    private final Label status = Ui.label("", "muted");
    private final Session session;
    private final AssetQueryService queries;
    private int request;

    FramePicker(Node owner, Session session, AssetQueryService queries) {
        this.session = session;
        this.queries = queries;
        dialog.initOwner(owner.getScene().getWindow());
        dialog.setTitle("选择正式画格");
        TextField name = new TextField();
        name.setPromptText("按画格名称搜索");
        name.setId("frame-search");
        results.setId("frame-results");
        versions.setId("frame-versions");
        results.setPrefSize(380, 225);
        results.setPlaceholder(new Label("没有匹配的画格"));
        versions.setMaxWidth(Double.MAX_VALUE);
        status.setWrapText(true);
        Button search = new Button("搜索");
        search.setOnAction(e -> search(name.getText().strip()));
        name.setOnAction(e -> search.fire());
        results.getSelectionModel().selectedItemProperty().addListener((p, old, frame) -> {
            versions.getItems().clear();
            if (frame != null) load(frame.item());
        });
        var pane = dialog.getDialogPane();
        pane.setContent(new VBox(8, Ui.row(6, name, search), results, versions, status));
        var choose = new ButtonType("选用此版", ButtonBar.ButtonData.OK_DONE);
        pane.getButtonTypes().addAll(choose, ButtonType.CANCEL);
        pane.lookupButton(choose).disableProperty().bind(versions.valueProperty().isNull());
        dialog.setResultConverter(type -> type == choose ? versions.getValue().item().ref() : null);
        dialog.setOnShown(e -> search(""));
        dialog.setOnHidden(e -> request++);
    }

    Optional<Ref> show() {
        return dialog.showAndWait();
    }

    private void search(String term) {
        int ticket = ++request;
        results.getItems().clear();
        versions.getItems().clear();
        status.setText("正在查找画格…");
        FrameQueries.search(queries, session, term.isEmpty() ? null : term)
                .thenAcceptAsync(result -> {
                    if (ticket != request) return;
                    if (result.status() != Status.OK) {
                        status.setText("搜索失败，请重试。" + result.problem().message());
                        return;
                    }
                    results.getItems().setAll(result.value().stream().map(Frame::new).toList());
                    status.setText("找到 " + results.getItems().size() + " 个画格，请选择画格和版次");
                }, Platform::runLater);
    }

    private void load(Summary frame) {
        int ticket = ++request;
        status.setText("正在查找可用版本…");
        FrameQueries.versions(queries, session, frame.id()).thenAcceptAsync(result -> {
            if (ticket != request) return;
            if (result.status() != Status.OK) {
                status.setText("版本读取失败，请重新选择。" + result.problem().message());
                return;
            }
            versions.getItems().setAll(result.value().stream()
                    .filter(v -> v.content() == Access.AVAILABLE && v.ability().selectable())
                    .map(Version::new).toList());
            versions.setPromptText("选择正式版本");
            status.setText(versions.getItems().isEmpty() ? "没有可用于排版的正式版本" : "可选择历史版本");
        }, Platform::runLater);
    }

    private record Frame(Summary item) {
        @Override public String toString() {
            return item.name() + " · " + item.versionCount() + " 版 · " + item.id().value().toString().substring(0, 8);
        }
    }

    private record Version(VersionInfo item) {
        @Override public String toString() {
            return "第 " + item.versionNumber() + " 版" + (item.ref().equals(item.current()) ? "（当前）" : "");
        }
    }
}
