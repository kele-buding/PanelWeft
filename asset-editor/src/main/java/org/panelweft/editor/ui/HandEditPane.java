package org.panelweft.editor.ui;

import java.io.File;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.panelweft.api.Code;
import org.panelweft.api.Link;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.model.HandEditState;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.HandEditController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.Workbench;

/** F04-UI5: register an external hand-edited frame as a new version of the selected base. */
public final class HandEditPane extends VBox {
    private final HandEditController controller;
    private final Workbench workbench;
    private final Consumer<Ref> onSaved;
    private final Label targetLabel = Ui.label("尚未选择目标画格", "subtitle");
    private final Label status = Ui.label("", "subtitle");
    private final Label conflict = Ui.label("", "warning");
    private final Label fileLabel = Ui.label("尚未选择手修文件", "muted");
    private final TextField nameField = new TextField();
    private final TextField sourceNoteField = new TextField();
    private final TextField changeNoteField = new TextField();
    private final Button chooseFile = Ui.button("选择手修文件…", Icon.FOLDER, this::chooseFile);
    private final Button confirmFormat;
    private final Button save = Ui.button("保存", Icon.SAVE, this::save);
    private final Button confirmDuplicate = Ui.button("确认同名并继续", Icon.CHECK, this::confirmDuplicate);
    private final Button rebase = Ui.button("重定基准后继续", Icon.REFRESH, this::rebase);
    private final Button cancelCheck;
    private final Button verify;
    private final Button retryAck;
    private final Button cancel = Ui.button("取消并释放准备", Icon.CLOSE, this::cancelAndRelease);
    private final VBox referencesBox = new VBox(4);
    private boolean refreshing;
    private Ref notifiedSaved;

    public HandEditPane(HandEditController controller, Workbench workbench, Ref initialBase,
                        Consumer<Ref> onSaved) {
        this.controller = controller;
        this.workbench = workbench;
        this.onSaved = onSaved == null ? ignored -> { } : onSaved;
        this.confirmFormat = Ui.button("格式差异确认", Icon.CHECK, () -> {
            controller.confirmFormat();
            refresh();
        });
        this.cancelCheck = Ui.button("取消核对", Icon.CLOSE, () -> {
            controller.cancelCheck();
            refresh();
        });
        this.verify = Ui.button("核对原操作", Icon.CHECK, controller::verifyUnknown);
        this.retryAck = Ui.button("重试确认交付", Icon.CHECK, controller.saves()::retryAcknowledge);
        setSpacing(8);
        nameField.setPromptText("名称（默认沿用基准版）");
        sourceNoteField.setPromptText("可选");
        changeNoteField.setPromptText("可选");
        save.getStyleClass().add("primary");
        conflict.setWrapText(true);
        conflict.managedProperty().bind(conflict.visibleProperty());
        nameField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onNameChanged(n); });
        sourceNoteField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onSourceNoteChanged(n); });
        changeNoteField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onChangeNoteChanged(n); });
        var actions = EditorLayout.actions(chooseFile, confirmFormat, save, confirmDuplicate, rebase, cancelCheck,
                verify, retryAck, cancel);
        getChildren().addAll(Ui.label("追加手修稿", "headline"), EditorLayout.wrap(targetLabel), actions,
                EditorLayout.wrap(status), conflict, EditorLayout.wrap(fileLabel),
                EditorLayout.field("画格名称", nameField), EditorLayout.notes(sourceNoteField, changeNoteField),
                Ui.label("实际引用", "section"), referencesBox);
        if (initialBase != null) {
            controller.selectTarget(initialBase.asset(), initialBase);
        }
        refresh();
    }

    public HandEditController controller() { return controller; }

    private void chooseFile() {
        if (!controller.state().baseLoaded()) {
            workbench.notifyUser("请先在资料库选择目标画格与基准版本", Optional.empty());
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择手修后的 PNG / JPEG");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("图片", "*.png", "*.jpg", "*.jpeg"));
        File file = chooser.showOpenDialog(getScene() == null ? null : getScene().getWindow());
        if (file == null) return;
        controller.chooseFile(file.toPath()).whenComplete((result, error) -> {
            if (controller.closed()) return;
            if (error != null || result == null || result.status() != Status.OK) {
                String message = result == null || result.problem() == null ? "准备手修文件未完成"
                        : EditorText.describe(result.problem());
                workbench.notifyUser(message, result == null ? Optional.empty() : Optional.ofNullable(result.problem()));
            }
            refresh();
        });
        refresh();
    }

    private void save() {
        run(controller.save(), "保存结果待核对");
    }

    private void confirmDuplicate() {
        run(controller.confirmDuplicate(), "确认结果待核对");
    }

    private void rebase() {
        run(controller.rebaseAndSave(), "重定基准结果待核对");
    }

    private void run(CompletionStage<Result<Receipt>> stage, String pending) {
        stage.whenComplete((result, error) -> {
            if (controller.closed()) return;
            if (error != null) {
                workbench.notifyUser("操作未完成，请保留输入", Optional.empty());
            } else if (result != null && result.status() != Status.OK) {
                workbench.notifyUser(EditorText.describe(result.problem()), Optional.ofNullable(result.problem()));
            }
            refresh();
            if (result != null && result.status() == Status.OK && controller.savedRef() != null
                    && !controller.savedRef().equals(notifiedSaved)) {
                notifiedSaved = controller.savedRef();
                onSaved.accept(controller.savedRef());
            }
        });
        refresh();
    }

    private void cancelAndRelease() {
        (controller.releasePending() ? controller.retryRelease() : controller.cancelAndRelease()).whenComplete((result, error) -> {
            if (controller.closed()) return;
            if (error != null || result == null || result.status() != Status.OK) {
                workbench.notifyUser(result == null || result.problem() == null ? "当前不能释放准备"
                        : EditorText.describe(result.problem()), result == null ? Optional.empty()
                        : Optional.ofNullable(result.problem()));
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
            HandEditState state = controller.state();
            if (state.base() == null) {
                targetLabel.setText("尚未选择目标画格");
            } else {
                targetLabel.setText("基准版本 V" + state.versionNumber()
                        + (state.baseChanged() ? " · 当前版本 V" + state.currentVersionNumber() : ""));
            }
            PreparedImage prepared = state.prepared();
            if (prepared != null) {
                fileLabel.setText("手修文件：" + prepared.image().format() + " · " + prepared.image().width()
                        + "×" + prepared.image().height()
                        + (prepared.extensionMismatch()
                        ? (state.formatConfirmed() ? " · 已确认格式差异" : " · 扩展名与真实格式不一致，需确认")
                        : ""));
            } else if (state.contentResource() != null && controller.dirtyDraft() && controller.drafts().lastHead() != null) {
                fileLabel.setText("已从草稿恢复图片");
            } else {
                fileLabel.setText("尚未选择手修文件");
            }
            if (!nameField.getText().equals(state.name())) nameField.setText(state.name());
            if (!sourceNoteField.getText().equals(state.sourceNote())) sourceNoteField.setText(state.sourceNote());
            if (!changeNoteField.getText().equals(state.changeNote())) changeNoteField.setText(state.changeNote());
            boolean editable = state.baseLoaded() && state.contentResource() != null;
            nameField.setEditable(editable);
            sourceNoteField.setEditable(editable);
            changeNoteField.setEditable(editable);
            referencesBox.getChildren().clear();
            if (state.inputs().isEmpty()) {
                referencesBox.getChildren().add(EditorLayout.wrap(Ui.label("本稿未添加引用，不会继承原稿的引用。", "muted")));
            } else {
                for (Link link : state.inputs()) {
                    referencesBox.getChildren().add(EditorLayout.wrap(Ui.label("引用位置 · " + link.position()
                            + " · " + EditorText.shortId(link.input().asset().value()) + " @ "
                            + EditorText.shortId(link.input().version().value()), "muted")));
                }
            }
            status.setText(statusText(state));
            status.getStyleClass().removeAll("subtitle", "error", "warning", "success");
            status.getStyleClass().add(state.saveStatus() == SaveStatus.AWAITING_VERIFY ? "warning"
                    : state.saveStatus() == SaveStatus.FAILED || state.saveStatus() == SaveStatus.CHECK ? "error"
                    : state.saveStatus() == SaveStatus.SAVED ? "success" : "subtitle");
            PendingCheck check = controller.pendingCheck();
            String conflictText = "";
            if (check != null) {
                conflictText = check.problem().code() == Code.DUPLICATE_NAME
                        ? "同类型已有同名资产，确认后为当前画格新增手修版本；取消可继续修改。"
                        : EditorText.describe(check.problem()) + "（本地文件与准备已保留）";
            } else if (state.pendingProblem() != null && state.saveStatus() == SaveStatus.FAILED) {
                conflictText = EditorText.describe(state.pendingProblem());
            }
            conflict.setText(conflictText);
            conflict.setVisible(!conflictText.isEmpty());
            chooseFile.setText(controller.needsOriginalFile() ? "重新选择原手修文件…" : "选择手修文件…");
            chooseFile.setDisable(!state.baseLoaded() || controller.saving()
                    || controller.hasPendingUnknown() && !controller.needsOriginalFile()
                    || controller.preparing() || controller.cleaning() || controller.releasePending());
            boolean mismatchUnconfirmed = controller.needsFormatConfirmation();
            confirmFormat.setVisible(mismatchUnconfirmed);
            confirmFormat.setManaged(mismatchUnconfirmed);
            save.setDisable(!controller.canSave());
            confirmDuplicate.setVisible(check != null && check.problem().code() == Code.DUPLICATE_NAME);
            confirmDuplicate.setManaged(confirmDuplicate.isVisible());
            boolean versionConflict = check != null && (check.problem().code() == Code.VERSION_CONFLICT
                    || check.problem().code() == Code.STRUCTURE_CONFLICT);
            var plan = controller.saves().planStep();
            rebase.setVisible(versionConflict && (plan == null || plan.independent()));
            rebase.setManaged(rebase.isVisible());
            cancelCheck.setVisible(check != null);
            cancelCheck.setManaged(check != null);
            verify.setVisible(controller.hasPendingUnknown());
            verify.setManaged(verify.isVisible());
            retryAck.setVisible(controller.saves().hasPendingAck());
            retryAck.setManaged(retryAck.isVisible());
            cancel.setText(controller.releasePending() ? "重试释放" : "暂存并释放图片");
            cancel.setVisible(controller.releasePending() || state.prepared() != null && !state.preparationReleased());
            cancel.setManaged(cancel.isVisible());
            cancel.setDisable(controller.saving() || controller.preparing() || controller.cleaning()
                    || controller.hasPendingUnknown() && !controller.releasePending());
        } finally {
            refreshing = false;
        }
    }

    private String statusText(HandEditState state) {
        if (controller.loadProblem() != null) return "读取画格失败，" + EditorText.describe(controller.loadProblem());
        if (!state.baseLoaded()) return state.pendingProblem() == null ? "正在读取画格…" : "读取画格失败，" + EditorText.describe(state.pendingProblem());
        if (controller.releasePending()) return "旧准备释放失败，请重试释放";
        if (controller.preparing()) return "正在准备手修图…";
        if (controller.saves().hasPendingAck()) return "交付确认失败，请重试确认交付";
        if (controller.needsOriginalFile()) return "较新输入缺少图像保护，请重新选择同一原文件，再核对原操作";
        if (controller.hasPendingUnknown()) return "保存结果待核对：请点击「核对原操作」，不要重复提交";
        switch (state.saveStatus()) {
            case SAVING: return "保存中…";
            case CHECK: return "需要核对（见下方说明）";
            case FAILED: return "保存失败：" + EditorText.describe(state.pendingProblem());
            case AWAITING_VERIFY: return "保存结果待核对";
            case SAVED:
                return state.unchanged() ? "与原稿一致，未新增版本（仍为 v" + state.versionNumber() + "）"
                        : "已保存 v" + state.versionNumber() + "（当前 v" + state.currentVersionNumber()
                        + " / 共 " + state.versionCount() + " 版）";
            default:
                if (state.prepared() != null && controller.needsFormatConfirmation()) return "请先确认扩展名与真实图片格式的差异";
                if (controller.dirtyDraft()) return EditorLayout.draftStatus(controller.drafts());
                return "已加载基准版本，请选择手修文件";
        }
    }
}
