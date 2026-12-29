package org.panelweft.editor.ui;

import java.io.File;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.panelweft.api.Code;
import org.panelweft.api.Problem;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.TxtImportController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.Workbench;

/** F05-UI1 P0 form: choose a TXT, preview the single chapter and confirm the first import. */
public final class NovelImportPane extends VBox {
    private final TxtImportController controller;
    private final Workbench workbench;
    private final Consumer<Ref> onImported;
    private final Label fileLabel = Ui.label("", "muted");
    private final Label status = Ui.label("", "subtitle");
    private final Label conflict = Ui.label("", "warning");
    private final TextField nameField = new TextField();
    private final TextField chapterTitleField = new TextField();
    private final TextField sourceNoteField = new TextField();
    private final TextField changeNoteField = new TextField();
    private final TextArea preview = new TextArea();
    private final Button choose;
    private final Button cancelRead;
    private final Button confirm;
    private final Button confirmDuplicate;
    private final Button verify;
    private final Button cancel;
    private final Button retryAck;
    private boolean refreshing;
    private Ref notifiedRef;

    public NovelImportPane(TxtImportController controller, Workbench workbench, Consumer<Ref> onImported) {
        this.controller = controller;
        this.workbench = workbench;
        this.onImported = onImported == null ? ignored -> { } : onImported;
        setSpacing(8);
        nameField.setPromptText("原文名称");
        chapterTitleField.setPromptText("章节标题（默认：第一章）");
        sourceNoteField.setPromptText("可选");
        changeNoteField.setPromptText("可选");
        HBox.setHgrow(nameField, Priority.ALWAYS);
        preview.setEditable(false);
        preview.setWrapText(true);
        preview.setPrefRowCount(14);
        nameField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onNameChanged(n); });
        chapterTitleField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onChapterTitleChanged(n); });
        sourceNoteField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onSourceNoteChanged(n); });
        changeNoteField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onChangeNoteChanged(n); });
        choose = Ui.button("选择 TXT…", Icon.FOLDER, this::chooseFile);
        cancelRead = Ui.button("取消读取", Icon.CLOSE, controller::cancel);
        confirm = Ui.button("确认导入", Icon.SAVE, this::confirmImport);
        confirm.getStyleClass().add("primary");
        confirmDuplicate = Ui.button("确认同名并继续", Icon.CHECK,
                () -> run(controller.confirmDuplicate(), "确认结果待核对"));
        verify = Ui.button("核对原操作", Icon.CHECK, controller::verifyUnknown);
        retryAck = Ui.button("重试确认交付", Icon.CHECK, controller.saves()::retryAcknowledge);
        cancel = Ui.button("放弃本次预览", Icon.CLOSE, () -> controller.cancel().thenAccept(result -> {
            if (!controller.closed() && result.status() != Status.OK) {
                workbench.notifyUser("未能放弃原文，已保留输入", Optional.of(result.problem()));
            }
        }));
        conflict.setWrapText(true);
        conflict.managedProperty().bind(conflict.visibleProperty());
        var actions = Ui.toolbar(choose, cancelRead, confirm, confirmDuplicate, verify, retryAck, cancel);
        var nameRow = Ui.row(8, Ui.label("原文名称*", "section"), nameField);
        var chapterRow = Ui.row(8, Ui.label("章节标题*", "section"), chapterTitleField);
        getChildren().addAll(Ui.label("导入小说原文（UTF-8 TXT）", "headline"), fileLabel, status,
                nameRow, chapterRow,
                Ui.row(8, Ui.label("来源备注（可选）", "muted"), sourceNoteField),
                Ui.row(8, Ui.label("变更说明（可选）", "muted"), changeNoteField),
                actions, conflict, preview);
        refresh();
    }

    public TxtImportController controller() { return controller; }

    private void chooseFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择 UTF-8 TXT");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("文本文件 (*.txt)", "*.txt"));
        File chosen = chooser.showOpenDialog(getScene() == null ? null : getScene().getWindow());
        if (chosen == null) return;
        controller.chooseFile(chosen.toPath());
        controller.readSource();
    }

    private void confirmImport() {
        run(controller.confirmImport(), "导入结果待核对");
    }

    private void run(CompletionStage<Result<Receipt>> stage, String pending) {
        stage.whenComplete((result, error) -> {
            if (controller.closed()) return;
            if (error != null) {
                workbench.notifyUser("操作未完成，请保留预览与输入", Optional.empty());
            } else if (result != null && result.status() != Status.OK) {
                workbench.notifyUser(EditorText.describe(result.problem()), Optional.ofNullable(result.problem()));
            }
            refresh();
        });
        refresh();
    }

    /** Re-reads controller state into controls. */
    public void refresh() {
        if (refreshing || controller.closed()) return;
        refreshing = true;
        try {
            fileLabel.setText(controller.file() == null ? "尚未选择文件" : "文件：" + controller.file().getFileName()
                    + (controller.previewing() ? " · 已读取 " + controller.source().length() + " 字符" : ""));
            if (!nameField.getText().equals(controller.name())) nameField.setText(controller.name());
            if (!chapterTitleField.getText().equals(controller.chapterTitle())) {
                chapterTitleField.setText(controller.chapterTitle());
            }
            if (!sourceNoteField.getText().equals(controller.sourceNote())) sourceNoteField.setText(controller.sourceNote());
            if (!changeNoteField.getText().equals(controller.changeNote())) changeNoteField.setText(controller.changeNote());
            preview.setText(controller.previewing() && controller.source() != null ? controller.source() : "");
            boolean editable = controller.previewing() && !controller.imported();
            nameField.setEditable(editable);
            chapterTitleField.setEditable(editable);
            sourceNoteField.setEditable(editable);
            changeNoteField.setEditable(editable);
            status.setText(statusText());
            status.getStyleClass().removeAll("subtitle", "error", "warning", "success");
            status.getStyleClass().add(controller.saveStatus() == SaveStatus.AWAITING_VERIFY ? "warning"
                    : controller.saveStatus() == SaveStatus.FAILED ? "error"
                    : controller.imported() ? "success" : "subtitle");
            PendingCheck check = controller.pendingCheck();
            String conflictText = "";
            if (check != null && check.problem().code() == Code.DUPLICATE_NAME) {
                conflictText = "已存在同名资产：" + check.problem().matches().size()
                        + " 项。确认后新建独立原文；取消可继续改名。";
            } else if (controller.saveProblem() != null && controller.saveStatus() == SaveStatus.FAILED) {
                conflictText = EditorText.describe(controller.saveProblem());
            }
            conflict.setText(conflictText);
            conflict.setVisible(!conflictText.isEmpty());
            choose.setDisable(!controller.canChooseFile());
            confirm.setText(controller.savedRef() != null ? "保存较新修改" : "确认导入");
            cancelRead.setVisible(controller.reading());
            cancelRead.setManaged(controller.reading());
            confirm.setDisable(!controller.canConfirm());
            confirm.setVisible(!controller.imported());
            confirm.setManaged(!controller.imported());
            confirmDuplicate.setVisible(check != null && check.problem().code() == Code.DUPLICATE_NAME);
            confirmDuplicate.setManaged(confirmDuplicate.isVisible());
            verify.setVisible(controller.hasPendingUnknown());
            verify.setManaged(verify.isVisible());
            retryAck.setVisible(controller.saves().hasPendingAck());
            retryAck.setManaged(retryAck.isVisible());
            cancel.setDisable(!controller.dirty() || controller.saving() || controller.hasPendingUnknown()
                    || controller.discarding() || controller.saves().hasPendingAck());
            if (controller.imported() && controller.saveStatus() == SaveStatus.SAVED
                    && !controller.saves().acknowledging() && !controller.saves().hasPendingAck()
                    && !controller.savedRef().equals(notifiedRef)) {
                notifiedRef = controller.savedRef();
                onImported.accept(notifiedRef);
            }
        } finally {
            refreshing = false;
        }
    }

    private String statusText() {
        if (controller.reading()) return "正在读取原文…";
        if (controller.readProblem() != null) return "读取失败：" + EditorText.describe(controller.readProblem());
        if (controller.saves().hasPendingAck()) return "交付确认失败，请重试确认交付";
        if (controller.imported()) {
            Ref ref = controller.savedRef();
            return "导入成功" + (ref == null ? "" : "：原文 " + EditorText.shortId(ref.asset().value()));
        }
        SaveStatus s = controller.saveStatus();
        if (s == SaveStatus.SAVING) return "保存中…";
        if (s == SaveStatus.CHECK) return "需要核对（见下方说明）";
        if (s == SaveStatus.FAILED) return "导入失败：" + EditorText.describe(controller.saveProblem());
        if (s == SaveStatus.AWAITING_VERIFY) return "导入结果待核对：请点击「核对原操作」，不要重复提交";
        if (controller.savedRef() != null && controller.dirty()) return "原文已导入，较新修改尚未保存";
        if (controller.previewing()) return "读取完成，请确认名称与章节标题后导入";
        return controller.file() == null ? "请选择 UTF-8 编码的 TXT 文件" : "等待读取";
    }
}
