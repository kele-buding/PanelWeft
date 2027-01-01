package org.panelweft.editor.ui;

import java.util.Optional;
import java.util.function.Consumer;
import javafx.beans.binding.Bindings;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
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
    private final StackPane previewFrame = new StackPane(previewView);
    private final Label previewLabel = Ui.label("", "muted");
    private final Label status = Ui.label("", "hint");
    private final Button confirm = Ui.button("选定", Icon.CHECK, this::confirm);
    private final Button retryPreview;
    private final Button refreshButton;
    private final Button moreAssets;
    private final Button moreVersions;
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
        moreAssets = Ui.button("更多图片", Icon.DOWN, controller::loadMoreAssets);
        moreVersions = Ui.button("更多版本", Icon.DOWN, controller::loadMoreVersions);
        this.refreshButton = Ui.icon(Icon.REFRESH, "刷新", () -> {
            controller.search(searchField.getText());
            refresh();
        });
        setSpacing(8);
        searchField.setPromptText("按资产名称查找");
        searchField.setOnAction(event -> controller.search(searchField.getText()));
        HBox.setHgrow(searchField, Priority.ALWAYS);
        var searchRow = Ui.row(6, searchField,
                Ui.icon(Icon.SEARCH, "查找", () -> controller.search(searchField.getText())),
                Ui.icon(Icon.CLOSE, "清空", () -> {
                    searchField.clear();
                    controller.search(null);
                }), refreshButton);
        searchRow.getStyleClass().add("search-field");
        assetList.setPlaceholder(Ui.label("无匹配资产", "muted"));
        assetList.setPrefHeight(130);
        assetList.setMinWidth(104);
        assetList.setAccessibleText("选择图片");
        assetList.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(Summary item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                setGraphic(Ui.row(6, Icon.kind(item.kind()).node(),
                        Ui.label(item.name(), "project-name"),
                        Ui.label("V" + item.currentVersionNumber() + " / 共 " + item.versionCount() + " 版", "muted")));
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
        versionList.setMinWidth(104);
        versionList.setAccessibleText("选择图片版本");
        versionList.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(VersionInfo item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                boolean current = item.ref().equals(item.current());
                setGraphic(Ui.row(6, Ui.badge("V" + item.versionNumber() + (current ? " 当前" : " 历史"),
                                current ? "accent" : "warning"),
                        Ui.label(item.ability().selectable() ? "可选" : "不可选 · " + EditorText.access(item.content()), "muted")));
                setText(null);
            }
        });
        versionList.getSelectionModel().selectedItemProperty().addListener((p, o, n) -> {
            if (!refreshing && n != null) {
                controller.selectVersion(n);
                refresh();
            }
        });
        // Fit the selected image proportionally into the available preview area at any width.
        previewFrame.setMinSize(0, 120);
        previewFrame.setPrefSize(240, 160);
        previewFrame.setMaxWidth(Double.MAX_VALUE);
        previewFrame.setAccessibleText("参考图预览");
        previewView.setPreserveRatio(true);
        previewView.setSmooth(true);
        previewView.fitWidthProperty().bind(Bindings.max(0, previewFrame.widthProperty().subtract(12)));
        previewView.fitHeightProperty().bind(Bindings.max(0, previewFrame.heightProperty().subtract(12)));
        var previewBox = new VBox(4, previewFrame, EditorLayout.wrap(previewLabel));
        var lists = new HBox(12, new VBox(4, Ui.label("图片", "section"), assetList, moreAssets),
                new VBox(4, Ui.label("版本", "section"), versionList, moreVersions));
        HBox.setHgrow(lists.getChildren().get(0), Priority.ALWAYS);
        HBox.setHgrow(lists.getChildren().get(1), Priority.ALWAYS);
        confirm.getStyleClass().add("primary");
        var actions = EditorLayout.actions(confirm, cancel, retryPreview);
        getChildren().addAll(searchRow, lists, previewBox, EditorLayout.wrap(status), actions);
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
            moreAssets.setManaged(controller.nextAssetOffset() != null);
            moreAssets.setVisible(moreAssets.isManaged());
            moreAssets.setDisable(controller.loadingMoreAssets());
            moreVersions.setManaged(controller.nextVersionOffset() != null);
            moreVersions.setVisible(moreVersions.isManaged());
            moreVersions.setDisable(controller.loadingMoreVersions());
            if (!assetList.getItems().equals(controller.assets())) assetList.getItems().setAll(controller.assets());
            if (controller.selectedSummary() != null) {
                assetList.getSelectionModel().select(controller.selectedSummary());
                if (assetList.getItems().contains(controller.selectedSummary())) {
                    assetList.scrollTo(controller.selectedSummary());
                }
            } else {
                assetList.getSelectionModel().clearSelection();
            }
            if (!versionList.getItems().equals(controller.versions())) versionList.getItems().setAll(controller.versions());
            if (controller.selectedVersion() != null) {
                versionList.getSelectionModel().select(controller.selectedVersion());
                if (versionList.getItems().contains(controller.selectedVersion())) {
                    versionList.scrollTo(controller.selectedVersion());
                }
            } else {
                versionList.getSelectionModel().clearSelection();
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
