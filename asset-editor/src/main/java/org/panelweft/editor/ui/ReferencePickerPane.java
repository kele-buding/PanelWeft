package org.panelweft.editor.ui;

import java.util.Optional;
import java.util.function.Consumer;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.Kind;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.VersionInfo;
import org.panelweft.editor.model.PreviewState;
import org.panelweft.editor.service.ReferencePickerController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.Workbench;

/** F04-UI3 shared version picker: search assets, load exact versions, prerequisite preview, confirm. */
public final class ReferencePickerPane extends VBox {
    private final ReferencePickerController controller;
    private final Workbench workbench;
    private final Consumer<Ref> onConfirmed;
    private final Runnable onCancel;
    private final TextField searchField = new TextField();
    private final ListView<Summary> assetList = new ListView<>();
    private final ListView<VersionInfo> versionList = new ListView<>();
    private final ImageView previewView = new ImageView();
    private final Label previewLabel = Ui.label("", "muted");
    private final Label status = Ui.label("", "hint");
    private final Button confirm = Ui.button("选定", Icon.CHECK, this::confirm);
    private final Button retryPreview;
    private final Button refreshButton;
    private final Button cancel = Ui.button("取消", Icon.CLOSE, this::cancel);
    private boolean refreshing;

    public ReferencePickerPane(ReferencePickerController controller, Workbench workbench,
                               Consumer<Ref> onConfirmed, Runnable onCancel) {
        this.controller = controller;
        this.workbench = workbench;
        this.onConfirmed = onConfirmed == null ? ignored -> { } : onConfirmed;
        this.onCancel = onCancel == null ? () -> { } : onCancel;
        this.retryPreview = Ui.button("重试预览", Icon.REFRESH, () -> {
            controller.retryPreview();
            refresh();
        });
        this.refreshButton = Ui.button("刷新", Icon.REFRESH, () -> {
            controller.reload();
            refresh();
        });
        setSpacing(8);
        searchField.setPromptText("按资产名称查找");
        searchField.setOnAction(event -> controller.search(searchField.getText()));
        HBox.setHgrow(searchField, Priority.ALWAYS);
        var searchRow = Ui.toolbar(Icon.SEARCH.node(), searchField,
                Ui.button("查找", Icon.SEARCH, () -> controller.search(searchField.getText())),
                Ui.button("清空", Icon.CLOSE, () -> {
                    searchField.clear();
                    controller.search(null);
                }), refreshButton);
        searchRow.getStyleClass().add("search-field");
        assetList.setPlaceholder(Ui.label("无匹配资产", "muted"));
        assetList.setPrefHeight(130);
        assetList.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(Summary item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                setGraphic(Ui.row(6, Icon.kind(item.kind()).node(),
                        Ui.label(item.name(), "project-name"),
                        Ui.label(EditorText.kind(item.kind()) + " · v" + item.currentVersionNumber()
                                + "/" + item.versionCount() + " · " + EditorText.shortId(item.id().value()), "muted")));
                setText(null);
            }
        });
        assetList.getSelectionModel().selectedItemProperty().addListener((p, o, n) -> {
            if (!refreshing && n != null) {
                controller.selectAsset(n);
                refresh();
            }
        });
        versionList.setPlaceholder(Ui.label("请选择资产查看版本", "muted"));
        versionList.setPrefHeight(130);
        versionList.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(VersionInfo item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                boolean current = item.ref().equals(item.current());
                setGraphic(Ui.row(6, Ui.badge("v" + item.versionNumber() + (current ? " 当前" : " 历史"),
                                current ? "accent" : "warning"),
                        Ui.label(item.content() + (item.inUse() ? " · 在用" : "")
                                + (item.ability().selectable() ? " · 可选" : " · 不可选"), "muted")));
                setText(null);
            }
        });
        versionList.getSelectionModel().selectedItemProperty().addListener((p, o, n) -> {
            if (!refreshing && n != null) {
                controller.selectVersion(n);
                refresh();
            }
        });
        previewView.setFitWidth(240);
        previewView.setFitHeight(150);
        previewView.setPreserveRatio(true);
        var previewBox = new VBox(4, Ui.label("所选版本预览", "section"), previewView, previewLabel);
        var lists = new HBox(12, new VBox(4, Ui.label("资产", "section"), assetList),
                new VBox(4, Ui.label("版本（具体版本）", "section"), versionList));
        HBox.setHgrow(lists.getChildren().get(0), Priority.ALWAYS);
        HBox.setHgrow(lists.getChildren().get(1), Priority.ALWAYS);
        var actions = Ui.toolbar(retryPreview, confirm, cancel, status);
        getChildren().addAll(Ui.label("选择具体版本", "headline"), searchRow, lists, previewBox, actions);
        refresh();
    }

    public ReferencePickerController controller() { return controller; }

    private void confirm() {
        Result<Ref> result = controller.confirm();
        if (result.status() != Status.OK) {
            workbench.notifyUser(EditorText.describe(result.problem()), Optional.ofNullable(result.problem()));
            refresh();
            return;
        }
        onConfirmed.accept(result.value());
        refresh();
    }

    private void cancel() {
        controller.cancel();
        onCancel.run();
        refresh();
    }

    /** Re-reads controller state into controls. */
    public void refresh() {
        if (refreshing) return;
        refreshing = true;
        try {
            if (!searchField.getText().isEmpty()
                    && (controller.searchModel().filter() == null
                    || controller.searchModel().filter().fragment() == null)
                    && controller.searchPhase() != org.panelweft.editor.model.LoadPhase.IDLE) {
                // Keep user input unless the model was explicitly cleared.
            }
            assetList.getItems().setAll(controller.assets());
            if (controller.selectedSummary() != null) {
                assetList.getSelectionModel().select(controller.selectedSummary());
            }
            versionList.getItems().setAll(controller.versions());
            if (controller.selectedVersion() != null) {
                versionList.getSelectionModel().select(controller.selectedVersion());
            }
            PreviewState preview = controller.previewState();
            if (preview != null && preview.image() instanceof javafx.scene.image.Image image) {
                previewView.setImage(image);
            } else {
                previewView.setImage(null);
            }
            if (preview != null && !preview.message().isEmpty()) {
                previewLabel.setText(preview.message() + (preview.retryable() ? "（可重试）" : ""));
            } else if (controller.verified()) {
                previewLabel.setText("已核对确切版本，可选定");
            } else if (controller.verifying()) {
                previewLabel.setText("正在核对所选版本与预览…");
            } else {
                previewLabel.setText("");
            }
            var probs = new StringBuilder();
            if (controller.searchProblem() != null) probs.append("资产读取失败：").append(EditorText.describe(controller.searchProblem())).append(" ");
            if (controller.versionsProblem() != null) probs.append("版本读取失败：").append(EditorText.describe(controller.versionsProblem())).append(" ");
            if (controller.confirmProblem() != null) probs.append(EditorText.describe(controller.confirmProblem()));
            status.setText(probs.toString());
            status.getStyleClass().removeAll("hint", "error");
            status.getStyleClass().add(probs.length() == 0 ? "hint" : "error");
            confirm.setDisable(!controller.canConfirm());
            retryPreview.setVisible(controller.previewState() != null && controller.previewState().isRetryable());
            retryPreview.setManaged(retryPreview.isVisible());
            refreshButton.setDisable(controller.searchPhase() == org.panelweft.editor.model.LoadPhase.LOADING);
        } finally {
            refreshing = false;
        }
    }

    /** Allowed kinds helper for reference-image picking from settings. */
    public static java.util.Set<Kind> imageKinds() {
        return java.util.Set.of(Kind.IMAGE);
    }
}
