package org.panelweft.editor.ui;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.Change;
import org.panelweft.api.Code;
import org.panelweft.api.Problem;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.Workbench;

/** The single CHARACTER / SCENE / PROP form. Field labels switch with the kind. */
public final class SettingsEditorPane extends VBox {
    private final SettingsEditorController controller;
    private final Workbench workbench;
    private final Label title = Ui.label("", "headline");
    private final Label status = Ui.label("", "subtitle");
    private final Label conflict = Ui.label("", "warning");
    private final Label message = Ui.label("", "hint");
    private final TextField name = new TextField();
    private final TextArea description = new TextArea();
    private final TextField sourceNote = new TextField();
    private final TextField changeNote = new TextField();
    private final Button save;
    private final Button confirmDuplicate;
    private final Button rebase;
    private final Button cancelCheck;
    private final Button verify;
    private final Button reload;
    private boolean refreshing;

    public SettingsEditorPane(SettingsEditorController controller, Workbench workbench) {
        this.controller = controller;
        this.workbench = workbench;
        setSpacing(8);
        conflict.setWrapText(true);
        conflict.managedProperty().bind(conflict.visibleProperty());
        message.setWrapText(true);
        description.setPrefRowCount(6);
        description.setWrapText(true);
        HBox.setHgrow(name, Priority.ALWAYS);
        name.textProperty().addListener((property, previous, next) -> {
            if (!refreshing) controller.onNameChanged(next);
        });
        description.textProperty().addListener((property, previous, next) -> {
            if (!refreshing) controller.onDescriptionChanged(next);
        });
        sourceNote.textProperty().addListener((property, previous, next) -> {
            if (!refreshing) controller.onSourceNoteChanged(next);
        });
        changeNote.textProperty().addListener((property, previous, next) -> {
            if (!refreshing) controller.onChangeNoteChanged(next);
        });
        save = Ui.button("保存", Icon.SAVE, () -> run(controller.save(), "保存结果待核对"));
        save.getStyleClass().add("primary");
        confirmDuplicate = Ui.button("确认同名并继续", Icon.CHECK, () -> run(controller.confirmDuplicate(), "确认结果待核对"));
        rebase = Ui.button("重定基准后继续", Icon.REFRESH, () -> run(controller.rebaseAndSave(), "重定基准结果待核对"));
        cancelCheck = Ui.button("取消核对", Icon.CLOSE, () -> {
            controller.cancelCheck();
            refresh();
        });
        verify = Ui.button("核对原操作", Icon.CHECK, () -> controller.verifyUnknown().whenComplete((lookup, error) ->
                workbench.notifyUser("已核对原保存操作", Optional.empty())));
        reload = Ui.button("重载当前版本…", Icon.REFRESH, this::reloadCurrent);
        var actions = Ui.toolbar(save, confirmDuplicate, rebase, cancelCheck, verify, reload);
        var nameRow = Ui.row(8, Ui.label("名称*", "section"), name);
        getChildren().addAll(title, status, nameRow, Ui.label("描述", "section"), description,
                Ui.label("来源备注（可选）", "muted"), sourceNote, Ui.label("变更说明（可选）", "muted"), changeNote,
                actions, conflict, message);
        refresh();
    }

    private void run(CompletionStage<Result<Receipt>> stage, String pendingText) {
        stage.whenComplete((result, error) -> {
            if (error != null) {
                workbench.notifyUser("操作未完成，请保留输入", Optional.empty());
            } else if (result != null && result.status() != Status.OK) {
                workbench.notifyUser(EditorText.describe(result.problem()), Optional.of(result.problem()));
            }
            refresh();
        });
        refresh();
    }

    private void reloadCurrent() {
        PendingCheck check = controller.pendingCheck();
        Ref current = currentRef(check);
        if (current == null) return;
        workbench.confirm("重新加载", "放弃本地修改并重新加载当前版本？").thenCompose(answer -> {
            if (answer.status() != Status.OK || !Boolean.TRUE.equals(answer.value())) {
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
            return controller.reloadFrom(current).toCompletableFuture();
        }).whenComplete((result, error) -> refresh());
    }

    private static Ref currentRef(PendingCheck check) {
        if (check == null || check.problem().differences().isEmpty()) return null;
        Change change = check.problem().differences().getFirst();
        return change.current();
    }

    /** Re-reads the controller state into the controls; called on every model change. */
    public void refresh() {
        if (refreshing) return;
        refreshing = true;
        try {
            var state = controller.state();
            String kindName = state.kind() == null ? "设定" : EditorText.kind(state.kind());
            String idPart = state.assetId() == null ? "新建" : EditorText.shortId(state.assetId().value());
            title.setText(kindName + "设定 · " + idPart
                    + (state.versionNumber() > 0 ? " · v" + state.versionNumber() : ""));
            if (!name.getText().equals(state.name())) name.setText(state.name());
            if (!description.getText().equals(state.description())) description.setText(state.description());
            if (!sourceNote.getText().equals(state.sourceNote())) sourceNote.setText(state.sourceNote());
            if (!changeNote.getText().equals(state.changeNote())) changeNote.setText(state.changeNote());
            boolean editable = !controller.readOnly() && state.kind() != null && controller.saveStatus() != SaveStatus.SAVING;
            name.setEditable(editable);
            description.setEditable(editable);
            sourceNote.setEditable(editable);
            changeNote.setEditable(editable);
            status.setText(statusText());
            status.getStyleClass().removeAll("subtitle", "error", "warning", "success");
            status.getStyleClass().add(statusStyle());
            PendingCheck check = controller.pendingCheck();
            String conflictText = conflictText(check);
            conflict.setText(conflictText);
            conflict.setVisible(!conflictText.isEmpty());
            save.setDisable(!controller.canSave());
            confirmDuplicate.setVisible(check != null && check.problem().code() == Code.DUPLICATE_NAME);
            confirmDuplicate.setManaged(confirmDuplicate.isVisible());
            boolean versionConflict = check != null && (check.problem().code() == Code.VERSION_CONFLICT
                    || check.problem().code() == Code.STRUCTURE_CONFLICT);
            rebase.setVisible(versionConflict);
            rebase.setManaged(versionConflict);
            cancelCheck.setVisible(check != null);
            cancelCheck.setManaged(check != null);
            verify.setVisible(controller.hasPendingUnknown());
            verify.setManaged(verify.isVisible());
            reload.setVisible(versionConflict && currentRef(check) != null);
            reload.setManaged(reload.isVisible());
            message.setText(controller.state().baseChanged()
                    ? "起始版本已变化：保存前需要对照当前版本重定基准，不自动覆盖。" : "");
        } finally {
            refreshing = false;
        }
    }

    private String statusStyle() {
        SaveStatus saveStatus = controller.saveStatus();
        if (saveStatus == SaveStatus.FAILED || saveStatus == SaveStatus.CHECK) return "error";
        if (saveStatus == SaveStatus.AWAITING_VERIFY) return "warning";
        if (saveStatus == SaveStatus.SAVED) return "success";
        return "subtitle";
    }

    private String statusText() {
        SaveStatus saveStatus = controller.saveStatus();
        if (saveStatus == SaveStatus.AWAITING_VERIFY) return "保存结果待核对：请点击「核对原操作」，不要重复提交";
        if (saveStatus == SaveStatus.SAVING) return "保存中…";
        if (saveStatus == SaveStatus.CHECK) return "需要核对（见下方说明）";
        if (saveStatus == SaveStatus.FAILED) return "保存失败：" + EditorText.describe(controller.state().pendingProblem());
        if (controller.dirty()) return "未保存（编辑序号 " + controller.sequence() + "）";
        if (controller.state().versionNumber() > 0) {
            return "已保存 v" + controller.state().versionNumber() + "（当前 v"
                    + controller.state().currentVersionNumber() + " / 共 " + controller.state().versionCount() + " 版）";
        }
        return controller.readOnly() ? "只读版本" : "新建设定";
    }

    private static String conflictText(PendingCheck check) {
        if (check == null) return "";
        Problem problem = check.problem();
        if (problem.code() == Code.DUPLICATE_NAME) {
            StringBuilder text = new StringBuilder("同名资产：");
            for (Ref match : problem.matches()) {
                text.append(EditorText.shortId(match.asset().value())).append(" @ v")
                        .append(EditorText.shortId(match.version().value())).append("  ");
            }
            text.append("\n确认后新建独立档案（仅新增一版）；取消可继续修改。");
            return text.toString();
        }
        if (problem.code() == Code.VERSION_CONFLICT || problem.code() == Code.STRUCTURE_CONFLICT) {
            StringBuilder text = new StringBuilder("起始版本已变：");
            for (Change change : problem.differences()) {
                text.append(EditorText.shortId(change.seen().version().value())).append(" → ")
                        .append(EditorText.shortId(change.current().version().value())).append("  ");
            }
            text.append("\n本地输入已保留。可「重定基准后继续」（新操作号），或取消/重载当前版本。");
            return text.toString();
        }
        return EditorText.describe(problem);
    }
}
