package org.panelweft.editor.ui;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.panelweft.api.Code;
import org.panelweft.api.Kind;
import org.panelweft.api.Receipt;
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
    private final Button retry = Ui.button("重试本项", Icon.REFRESH, this::retry);
    private final Button applyFields = Ui.button("应用修改", Icon.EDIT, this::applyFields);
    private final List<Path> chosen = new ArrayList<>();
    private final Label chosenLabel = Ui.label("尚未选择文件", "muted");
    private boolean refreshing;

    public ImageImportPane(ImageImportController controller, Workbench workbench) {
        this.controller = controller;
        this.workbench = workbench;
        cancelRemaining = Ui.button("取消剩余", Icon.CLOSE, () -> {
            controller.cancelRemaining();
            refresh();
        });
        setSpacing(8);
        kindBox.getItems().setAll("作为素材 IMAGE", "作为新画格 FRAME");
        kindBox.setValue(kindBox.getItems().getFirst());
        list.setPlaceholder(Ui.label("尚未开始导入", "muted"));
        list.setPrefHeight(200);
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
                setGraphic(box);
                setText(null);
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((p, o, n) -> refreshFields(n));
        start.getStyleClass().add("primary");
        var actions = Ui.toolbar(chooseFiles, kindBox, start, cancelRemaining);
        var rowActions = Ui.toolbar(confirmFormat, confirmDuplicate, abandon, verify, retry, applyFields);
        var editRow = Ui.row(6, Ui.label("名称*", "muted"), nameField,
                Ui.label("来源备注", "muted"), sourceNoteField, Ui.label("变更说明", "muted"), changeNoteField);
        HBox.setHgrow(nameField, Priority.ALWAYS);
        HBox.setHgrow(sourceNoteField, Priority.ALWAYS);
        HBox.setHgrow(changeNoteField, Priority.ALWAYS);
        getChildren().addAll(Ui.label("导入图片（PNG / JPEG）", "headline"), chosenLabel, actions, progressLabel,
                list, editRow, rowActions, statusLabel);
        refresh();
    }

    public ImageImportController controller() { return controller; }

    private void chooseFiles() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择图片（PNG / JPEG）");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("图片", "*.png", "*.jpg", "*.jpeg"));
        List<File> files = chooser.showOpenMultipleDialog(getScene() == null ? null : getScene().getWindow());
        if (files == null || files.isEmpty()) return;
        chosen.clear();
        for (File file : files) chosen.add(file.toPath());
        chosenLabel.setText("已选 " + chosen.size() + " 个文件（按选择顺序串行导入）");
        refresh();
    }

    private void start() {
        if (chosen.isEmpty()) {
            statusLabel.setText("请先选择文件");
            return;
        }
        Kind kind = kindBox.getValue() != null && kindBox.getValue().contains("FRAME") ? Kind.FRAME : Kind.IMAGE;
        List<ImportItemInput> inputs = new ArrayList<>();
        for (Path path : chosen) {
            String fileName = path.getFileName().toString();
            int dot = fileName.lastIndexOf('.');
            inputs.add(new ImportItemInput(path, dot > 0 ? fileName.substring(0, dot) : fileName, null, null));
        }
        Result<org.panelweft.api.Unit> started = controller.startBatch(kind, inputs);
        if (started.status() != Status.OK) {
            workbench.notifyUser(EditorText.describe(started.problem()), Optional.ofNullable(started.problem()));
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
        Result<org.panelweft.api.Unit> result = controller.abandonItem(item);
        if (result.status() != Status.OK) {
            workbench.notifyUser(EditorText.describe(result.problem()), Optional.ofNullable(result.problem()));
        }
        refresh();
    }

    private void verify() {
        ImportItemState item = selectedItem();
        if (item == null) return;
        controller.verifyItem(item).whenComplete((lookup, error) -> {
            if (error != null || lookup == null || lookup.status() != Status.OK) {
                workbench.notifyUser("核对未完成，请稍后重试", Optional.empty());
            }
            refresh();
        });
        refresh();
    }

    private void retry() {
        ImportItemState item = selectedItem();
        if (item == null) return;
        controller.retryItem(item).whenComplete((result, error) -> refresh());
        refresh();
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
            case WAITING_FORMAT -> "待确认格式差异";
            case SUBMITTING -> "提交中…";
            case SUCCESS -> "已完成" + (item.savedRef() == null ? "" : " · " + EditorText.shortId(item.savedRef().asset().value()));
            case NEEDS_CONFIRM -> "待确认同名";
            case FAILED -> item.abandoned() ? "已放弃（本项）" : "失败";
            case UNKNOWN -> "结果待核对";
            case NOT_STARTED -> "未开始";
        };
    }

    /** Re-reads controller and batch state into controls. */
    public void refresh() {
        if (refreshing) return;
        refreshing = true;
        try {
            ImportBatchState batch = controller.batch();
            ImportItemState selected = list.getSelectionModel().getSelectedItem();
            if (batch == null) {
                list.getItems().clear();
                progressLabel.setText("尚未开始导入");
                statusLabel.setText("选择文件后开始导入；一批只使用一种类型。");
                cancelRemaining.setDisable(true);
            } else {
                list.getItems().setAll(batch.items());
                if (selected != null && batch.items().contains(selected)) {
                    list.getSelectionModel().select(selected);
                }
                progressLabel.setText("已处理 " + batch.processedCount() + " / " + batch.total() + " · " + batch.summary());
                statusLabel.setText(batch.running() ? "导入中：逐项准备、确认并提交，等待确认时暂停本批。"
                        : "本批结束：" + batch.summary());
                cancelRemaining.setDisable(!batch.running());
            }
            boolean running = batch != null && batch.running();
            chooseFiles.setDisable(running);
            kindBox.setDisable(running);
            start.setDisable(running);
            ImportItemState item = selectedItem();
            boolean any = item != null;
            confirmFormat.setDisable(!any || item.phase() != ImportPhase.WAITING_FORMAT);
            confirmDuplicate.setDisable(!any || item.phase() != ImportPhase.NEEDS_CONFIRM
                    || item.problem() == null || item.problem().code() != Code.DUPLICATE_NAME);
            abandon.setDisable(!any || (item.phase() != ImportPhase.WAITING_FORMAT
                    && item.phase() != ImportPhase.NEEDS_CONFIRM));
            verify.setDisable(!any || item.phase() != ImportPhase.UNKNOWN);
            retry.setDisable(!any || item.phase() != ImportPhase.FAILED || item.abandoned()
                    || item.prepared() == null || item.preparationReleased());
            applyFields.setDisable(!any || item.phase() == ImportPhase.SUBMITTING
                    || item.phase() == ImportPhase.UNKNOWN || item.phase() == ImportPhase.PREPARING);
        } finally {
            refreshing = false;
        }
    }
}
