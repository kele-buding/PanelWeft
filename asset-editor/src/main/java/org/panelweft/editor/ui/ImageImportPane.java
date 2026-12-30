package org.panelweft.editor.ui;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.panelweft.api.Code;
import org.panelweft.api.Kind;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.model.ImportBatchState;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.Workbench;

/** F04-UI4 embedded import subpage: multi-file selection, serial progress and row decisions. */
public final class ImageImportPane extends VBox {
    private final ImageImportController controller;
    private final Workbench workbench;
    private final Label progressLabel = Ui.label("", "subtitle");
    private final Label statusLabel = Ui.label("", "hint");
    private final ComboBox<String> kindBox = new ComboBox<>();
    private final ListView<ImportItemState> list = new ListView<>();
    private final TextField nameField = new TextField();
    private final TextField sourceNoteField = new TextField();
    private final TextField changeNoteField = new TextField();
    private final Button chooseFiles = Ui.button("多选文件…", Icon.FOLDER, this::chooseFiles);
    private final Button start = Ui.button("开始导入", Icon.PLAY, this::start);
    private final Button cancelRemaining;
    private final Button confirmFormat = Ui.button("格式差异确认", Icon.CHECK, this::confirmFormat);
    private final Button confirmDuplicate = Ui.button("确认同名并继续", Icon.CHECK, this::confirmDuplicate);
    private final Button abandon = Ui.button("放弃本项", Icon.CLOSE, this::abandon);
    private final Button verify = Ui.button("核对原操作", Icon.CHECK, this::verify);
    private final Button locate = Ui.button("定位待核对项", Icon.SEARCH, this::locatePending);
    private final Button retryAck = Ui.button("重试确认交付", Icon.REFRESH, this::retryAcknowledge);
    private final Button retry = Ui.button("重试本项", Icon.REFRESH, this::retry);
    private final Button applyFields = Ui.button("应用修改", Icon.EDIT, this::applyFields);
    private final List<Path> chosen = new ArrayList<>();
    private final Label chosenLabel = Ui.label("尚未选择文件", "muted");
    private final VBox itemDetails = new VBox(6);
    private boolean refreshing;

    public ImageImportPane(ImageImportController controller, Workbench workbench) {
        this.controller = controller;
        this.workbench = workbench;
        cancelRemaining = Ui.button("取消剩余", Icon.CLOSE, () -> {
            controller.cancelRemaining();
            refresh();
        });
        setSpacing(8);
        kindBox.getItems().setAll("图片素材", "新画格");
        kindBox.setAccessibleText("导入为");
        kindBox.setValue(kindBox.getItems().getFirst());
        list.setPlaceholder(Ui.label("尚未开始导入", "muted"));
        list.setPrefHeight(214);
        VBox.setVgrow(list, Priority.ALWAYS);
        list.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(ImportItemState item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    return;
                }
                var title = Ui.label(item.name(), "project-name");
                var meta = Ui.label(phaseText(item), "muted");
                var box = new VBox(2, title, meta);
                if (item.problem() != null && item.phase() != ImportPhase.SUCCESS) {
                    box.getChildren().add(Ui.label(EditorText.describe(item.problem()), "error"));
                }
                if (item.releaseProblem() != null) {
                    box.getChildren().add(Ui.label("释放失败，" + EditorText.describe(item.releaseProblem()), "error"));
                }
                if (item.pendingDelivery() != null && !item.acknowledging()) {
                    box.getChildren().add(Ui.label("确认交付失败，请重试确认交付", "error"));
                }
                setGraphic(box);
                setText(null);
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((p, o, n) -> refreshFields(n));
        start.getStyleClass().add("primary");
        var actions = EditorLayout.actions(chooseFiles, kindBox, start, cancelRemaining, locate);
        var rowActions = EditorLayout.actions(confirmFormat, confirmDuplicate, verify, retryAck, retry, abandon);
        itemDetails.getChildren().addAll(EditorLayout.field("名称", nameField),
                EditorLayout.notes(sourceNoteField, changeNoteField), applyFields);
        for (var button : List.of(confirmFormat, confirmDuplicate, verify, retryAck, retry, abandon, locate, cancelRemaining)) {
            button.managedProperty().bind(button.visibleProperty());
        }
        itemDetails.managedProperty().bind(itemDetails.visibleProperty());
        rowActions.visibleProperty().bind(confirmFormat.visibleProperty().or(confirmDuplicate.visibleProperty())
                .or(verify.visibleProperty()).or(retryAck.visibleProperty()).or(retry.visibleProperty()).or(abandon.visibleProperty()));
        rowActions.managedProperty().bind(rowActions.visibleProperty());
        getChildren().addAll(Ui.label("导入图片", "headline"), actions, EditorLayout.wrap(chosenLabel),
                EditorLayout.wrap(progressLabel), list, EditorLayout.wrap(statusLabel), rowActions, itemDetails);
        refresh();
    }

    public ImageImportController controller() { return controller; }

    private void chooseFiles() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择图片（PNG / JPEG）");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("图片", "*.png", "*.jpg", "*.jpeg"));
        List<File> files = chooser.showOpenMultipleDialog(getScene() == null ? null : getScene().getWindow());
        if (controller.closed() || files == null || files.isEmpty()) return;
        acceptFiles(files.stream().map(File::toPath).toList());
    }

    private void acceptFiles(List<Path> paths) {
        if (controller.closed() || paths.isEmpty() || controller.leaveBlockReason() != null) return;
        chosen.clear();
        chosen.addAll(paths);
        chosenLabel.setText("已选 " + chosen.size() + " 个文件");
        refresh();
    }

    private void start() {
        if (chosen.isEmpty()) {
            statusLabel.setText("请先选择文件");
            return;
        }
        Kind kind = kindBox.getSelectionModel().getSelectedIndex() == 1 ? Kind.FRAME : Kind.IMAGE;
        List<ImportItemInput> inputs = new ArrayList<>();
        for (Path path : chosen) {
            String fileName = path.getFileName().toString();
            int dot = fileName.lastIndexOf('.');
            inputs.add(new ImportItemInput(path, dot > 0 ? fileName.substring(0, dot) : fileName, null, null));
        }
        Result<org.panelweft.api.Unit> started = controller.startBatch(kind, inputs);
        if (started.status() != Status.OK) {
            workbench.notifyUser(EditorText.describe(started.problem()), Optional.ofNullable(started.problem()));
        } else {
            chosen.clear();
            chosenLabel.setText("");
        }
        refresh();
    }

    private ImportItemState selectedItem() {
        return list.getSelectionModel().getSelectedItem();
    }

    private void confirmDuplicate() {
        ImportItemState item = selectedItem();
        if (item == null) return;
        controller.confirmDuplicate(item);
        refresh();
    }

    private void confirmFormat() {
        ImportItemState item = selectedItem();
        if (item == null) return;
        Result<org.panelweft.api.Unit> result = controller.confirmFormat(item);
        if (result.status() != Status.OK) {
            workbench.notifyUser(EditorText.describe(result.problem()), Optional.ofNullable(result.problem()));
        }
        refresh();
    }

    private void abandon() {
        ImportItemState item = selectedItem();
        if (item == null) return;
        controller.abandonItemAsync(item);
    }

    // Asynchronous updates, including errors, arrive through the controller's UI listener.
    private void verify() {
        ImportItemState item = selectedItem();
        if (item != null) controller.verifyItem(item);
    }

    private void locatePending() {
        for (ImportItemState item : list.getItems()) {
            if (item.phase() == ImportPhase.UNKNOWN) {
                list.getSelectionModel().select(item);
                list.scrollTo(item);
                list.requestFocus();
                return;
            }
        }
    }

    private void retryAcknowledge() {
        ImportItemState item = selectedItem();
        if (item != null) controller.retryAcknowledge(item);
    }

    private void retry() {
        ImportItemState item = selectedItem();
        if (item != null) controller.retryItem(item);
    }

    private void applyFields() {
        ImportItemState item = selectedItem();
        if (item == null) return;
        Result<org.panelweft.api.Unit> result = controller.updateItem(item, nameField.getText(),
                sourceNoteField.getText(), changeNoteField.getText());
        if (result.status() != Status.OK) {
            workbench.notifyUser(EditorText.describe(result.problem()), Optional.ofNullable(result.problem()));
        }
        refresh();
    }

    private void refreshFields(ImportItemState item) {
        if (refreshing) return;
        refreshing = true;
        try {
            if (item == null) {
                nameField.clear();
                sourceNoteField.clear();
                changeNoteField.clear();
            } else {
                nameField.setText(item.name());
                sourceNoteField.setText(item.sourceNote() == null ? "" : item.sourceNote());
                changeNoteField.setText(item.changeNote() == null ? "" : item.changeNote());
            }
        } finally {
            refreshing = false;
        }
        refresh();
    }

    private static String phaseText(ImportItemState item) {
        return switch (item.phase()) {
            case WAITING -> "等待";
            case PREPARING -> "准备中…";
            case WAITING_FORMAT -> "请确认扩展名与实际格式不一致 · " + item.prepared().image().format();
            case SUBMITTING -> "提交中…";
            case SUCCESS -> "已完成";
            case NEEDS_CONFIRM -> "待确认同名";
            case FAILED -> item.abandoned() ? "已放弃（本项）" : "失败";
            case UNKNOWN -> "结果待核对";
            case NOT_STARTED -> "未开始";
        };
    }

    /** Re-reads controller and batch state into controls. */
    public void refresh() {
        if (refreshing || controller.closed()) return;
        refreshing = true;
        try {
            ImportBatchState batch = controller.batch();
            String blocked = controller.leaveBlockReason();
            if (batch == null) {
                list.getItems().clear();
                progressLabel.setText("");
                statusLabel.setText("支持 PNG 和 JPEG。每批文件按所选类型逐一导入。");
                cancelRemaining.setDisable(true);
            } else {
                if (list.getItems().isEmpty() || list.getItems().getFirst() != batch.items().getFirst()) {
                    list.getSelectionModel().clearSelection();
                    nameField.clear();
                    sourceNoteField.clear();
                    changeNoteField.clear();
                    list.getItems().setAll(batch.items());
                } else {
                    list.refresh();
                }
                progressLabel.setText(batch.summary());
                statusLabel.setText(blocked == null ? "" : blocked);
                cancelRemaining.setDisable(!batch.running());
            }
            chooseFiles.setDisable(blocked != null);
            kindBox.setDisable(blocked != null);
            start.setDisable(blocked != null || chosen.isEmpty());
            locate.setDisable(!controller.hasPendingUnknown());
            ImportItemState item = selectedItem();
            boolean any = item != null;
            boolean editable = any && item.editable();
            confirmFormat.setDisable(!editable || item.phase() != ImportPhase.WAITING_FORMAT);
            confirmDuplicate.setDisable(!editable || item.phase() != ImportPhase.NEEDS_CONFIRM
                    || item.problem() == null || item.problem().code() != Code.DUPLICATE_NAME);
            abandon.setText(any && item.releaseProblem() != null ? "重试释放" : "放弃本项");
            abandon.setDisable(!any || item.releasing() || item.pendingDelivery() != null
                    || (!item.awaitingDecision() && item.releaseProblem() == null));
            verify.setDisable(!any || item.phase() != ImportPhase.UNKNOWN || controller.verifying(item));
            retryAck.setDisable(!any || item.pendingDelivery() == null || item.acknowledging());
            retry.setDisable(!controller.canRetry(item));
            itemDetails.setVisible(editable);
            cancelRemaining.setVisible(batch != null && batch.running());
            locate.setVisible(controller.hasPendingUnknown());
            confirmFormat.setVisible(any && item.phase() == ImportPhase.WAITING_FORMAT);
            confirmDuplicate.setVisible(any && item.phase() == ImportPhase.NEEDS_CONFIRM);
            verify.setVisible(any && item.phase() == ImportPhase.UNKNOWN);
            retryAck.setVisible(any && item.pendingDelivery() != null && !item.acknowledging());
            retry.setVisible(!retry.isDisabled());
            abandon.setVisible(!abandon.isDisabled());
            applyFields.setDisable(!editable);
            nameField.setDisable(!editable);
            sourceNoteField.setDisable(!editable);
            changeNoteField.setDisable(!editable);
        } finally {
            refreshing = false;
        }
    }
}
