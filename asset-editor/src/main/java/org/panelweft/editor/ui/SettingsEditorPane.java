package org.panelweft.editor.ui;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Change;
import org.panelweft.api.Code;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.Problem;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Use;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.ReferenceSlot;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.service.ReferencePickerController;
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
    private final Button previewRebase;
    private final Button rebase;
    private final Button cancelCheck;
    private final Button verify;
    private final Button retryAck;
    private final Button retryDraft;
    private final Button reload;
    private final PreviewLoader previews;
    private final VBox referenceHost = new VBox(6);
    private final Label referencesLabel = Ui.label("无参考图", "muted");
    private ReferencePickerController picker;
    private ReferencePickerPane pickerPane;
    private boolean refreshing;

    public SettingsEditorPane(SettingsEditorController controller, Workbench workbench) {
        this(controller, workbench, null);
    }

    public SettingsEditorPane(SettingsEditorController controller, Workbench workbench, PreviewLoader previews) {
        this.controller = controller;
        this.workbench = workbench;
        this.previews = previews;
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
        previewRebase = Ui.button("查看当前稿并对照", Icon.EYE, this::loadRebasePreview);
        rebase = Ui.button("确认重定基准并继续", Icon.REFRESH, () -> run(controller.rebaseAndSave(), "重定基准结果待核对"));
        cancelCheck = Ui.button("取消核对", Icon.CLOSE, () -> {
            controller.cancelCheck();
            refresh();
        });
        verify = Ui.button("核对原操作", Icon.CHECK, this::verifyUnknown);
        retryAck = Ui.button("重试确认交付", Icon.CHECK, this::retryAck);
        retryDraft = Ui.button("重试暂存", Icon.REFRESH, () -> {
            controller.retryDraft();
            refresh();
        });
        reload = Ui.button("重载当前版本…", Icon.REFRESH, this::reloadCurrent);
        var actions = Ui.toolbar(save, confirmDuplicate, previewRebase, rebase, cancelCheck, verify,
                retryAck, retryDraft, reload);
        var nameRow = Ui.row(8, Ui.label("名称*", "section"), name);
        var addReference = Ui.button("添加参考图…", Icon.PLUS, this::openReferencePicker);
        var referenceActions = Ui.toolbar(addReference);
        referencesLabel.setWrapText(true);
        getChildren().addAll(title, status, nameRow, Ui.label("描述", "section"), description,
                Ui.label("参考图", "section"), referencesLabel, referenceActions, referenceHost,
                Ui.label("来源备注（可选）", "muted"), sourceNote, Ui.label("变更说明（可选）", "muted"), changeNote,
                actions, conflict, message);
        refresh();
    }

    private void openReferencePicker() {
        if (previews == null) {
            workbench.notifyUser("参考图预览未装配", Optional.empty());
            return;
        }
        closeReferencePicker();
        picker = new ReferencePickerController(controller.session(), controller.queries(), null, previews,
                controller.scheduler(), () -> !controller.closed(), this::refresh);
        picker.start(Set.of(Kind.IMAGE), Use.REFERENCE_IMAGE);
        pickerPane = new ReferencePickerPane(picker, workbench, ref -> {
            String display = picker.selectedSummary() == null ? "" : picker.selectedSummary().name();
            long number = picker.selectedVersion() == null ? 0 : picker.selectedVersion().versionNumber();
            controller.addReference(ref, display, number);
            closeReferencePicker();
        }, this::closeReferencePicker);
        referenceHost.getChildren().setAll(pickerPane);
        refresh();
    }

    private void closeReferencePicker() {
        if (picker != null) {
            picker.close();
            picker = null;
        }
        pickerPane = null;
        referenceHost.getChildren().clear();
        refresh();
    }

    private void run(CompletionStage<Result<Receipt>> stage, String pendingText) {
        stage.whenComplete((result, error) -> {
            if (controller.closed()) return;
            if (error != null) {
                workbench.notifyUser("操作未完成，请保留输入", Optional.empty());
            } else if (result != null && result.status() != Status.OK) {
                workbench.notifyUser(EditorText.describe(result.problem()), Optional.of(result.problem()));
            }
            refresh();
        });
        refresh();
    }

    private void verifyUnknown() {
        controller.verifyUnknown().whenComplete((lookup, error) -> {
            if (controller.closed()) return;
            workbench.notifyUser(verifyMessage(lookup, error, controller),
                    lookup != null && lookup.status() == Status.OK
                            && lookup.value().outcome().status() == Status.FAILED
                            ? Optional.ofNullable(lookup.value().outcome().problem()) : Optional.empty());
            refresh();
        });
    }

    /** Maps the receipt lookup outcome to an accurate verification message. */
    public static String verifyMessage(Result<Lookup> lookup, Throwable error, SettingsEditorController controller) {
        if (error != null || lookup == null || lookup.status() != Status.OK) {
            return "暂时无法查询原保存操作，请保留输入稍后重试";
        }
        Result<Receipt> inner = lookup.value().outcome();
        return switch (inner.status()) {
            case UNKNOWN -> "原保存仍待核对，请保留输入稍后重试";
            case CHECK -> "原保存需要核对冲突，请查看差异后再确认";
            case FAILED -> "原保存已确定失败，输入已保留";
            case OK -> controller.hasPendingUnknown()
                    ? "已取回保存结果，正在应用并核对绑定，请稍候"
                    : "已核对并应用原保存结果";
        };
    }

    private void loadRebasePreview() {
        controller.loadRebasePreview().whenComplete((result, error) -> {
            if (controller.closed()) return;
            if (error != null || result == null || result.status() != Status.OK) {
                workbench.notifyUser(result == null ? "无法读取当前正式稿"
                                : "无法读取当前正式稿：" + EditorText.describe(result.problem()),
                        result == null ? Optional.empty() : Optional.of(result.problem()));
            }
            refresh();
        });
    }

    private void retryAck() {
        controller.retryAcknowledge().whenComplete((result, error) -> {
            if (controller.closed()) return;
            if (error != null || result == null || result.status() != Status.OK) {
                workbench.notifyUser("交付确认仍未成功，请稍后重试", Optional.empty());
            } else {
                workbench.notifyUser("已确认交付", Optional.empty());
            }
            refresh();
        });
    }

    private void reloadCurrent() {
        PendingCheck check = controller.pendingCheck();
        Ref current = currentRef(check);
        if (current == null) return;
        long revision = controller.sequence();
        controller.scheduler().deliver(() -> workbench.confirm("重新加载", "放弃本地修改并重新加载当前版本？"))
                .thenCompose(answer -> {
            if (controller.closed() || revision != controller.sequence() || check != controller.pendingCheck()
                    || answer.status() != Status.OK || !Boolean.TRUE.equals(answer.value())) {
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
            return controller.reloadFrom(current).thenApply(result -> {
                if (!controller.closed() && result.status() != Status.OK) {
                    workbench.notifyUser("重载未完成：" + EditorText.describe(result.problem()),
                            Optional.ofNullable(result.problem()));
                }
                return result;
            });
        }).whenComplete((result, error) -> {
            if (!controller.closed()) refresh();
        });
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
            // Saving freezes the submitted snapshot and blocks duplicate submits; it does not lock
            // the form, so the user can keep typing sequence 9 while sequence 8 is in flight.
            boolean editable = controller.fieldsEditable();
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
            previewRebase.setVisible(versionConflict);
            previewRebase.setManaged(versionConflict);
            previewRebase.setDisable(versionConflict && controller.rebaseReady());
            rebase.setVisible(versionConflict);
            rebase.setManaged(versionConflict);
            rebase.setDisable(!controller.rebaseReady());
            cancelCheck.setVisible(check != null);
            cancelCheck.setManaged(check != null);
            verify.setVisible(controller.hasPendingUnknown());
            verify.setManaged(verify.isVisible());
            retryAck.setVisible(controller.hasPendingAck());
            retryAck.setManaged(retryAck.isVisible());
            boolean draftRetry = controller.draftProblem() != null && controller.dirty()
                    && !controller.drafts().savePaused() && !controller.drafts().putInFlight();
            retryDraft.setVisible(draftRetry);
            retryDraft.setManaged(draftRetry);
            reload.setVisible(versionConflict && currentRef(check) != null);
            reload.setManaged(reload.isVisible());
            message.setText(advisoryText(check));
            if (pickerPane != null) {
                pickerPane.refresh();
            } else {
                referenceHost.getChildren().clear();
                boolean any = false;
                StringBuilder summary = new StringBuilder();
                for (ReferenceSlot slot : state.references()) {
                    any = true;
                    String name = slot.displayName().isBlank()
                            ? EditorText.shortId(slot.ref().asset().value()) : slot.displayName();
                    String version = slot.versionNumber() > 0 ? "v" + slot.versionNumber()
                            : EditorText.shortId(slot.ref().version().value());
                    summary.append(name).append(" ").append(version)
                            .append(slot.removalPending() ? "（待解除）" : "").append("  ");
                    var toggle = Ui.button(slot.removalPending() ? "撤销解除" : "解除", Icon.CLOSE, () -> {
                        controller.toggleReferenceRemoval(slot);
                    });
                    toggle.setDisable(controller.readOnly());
                    referenceHost.getChildren().add(Ui.row(6,
                            Ui.label(name + " · " + version + " · " + slot.position(), "muted"), toggle));
                }
                referencesLabel.setText(any ? summary.toString().strip() : "无参考图");
            }
        } finally {
            refreshing = false;
        }
    }

    private String advisoryText(PendingCheck check) {
        var lines = new java.util.ArrayList<String>();
        if (controller.state().baseChanged()) {
            lines.add("起始版本已变化：保存前需要对照当前版本重定基准，不自动覆盖。");
        }
        if (controller.draftConflict()) {
            lines.add("草稿次序冲突：已保留本地输入，请核对后再保存。");
        } else if (controller.draftProblem() != null && controller.dirty()) {
            lines.add("草稿暂存失败：" + EditorText.describe(controller.draftProblem())
                    + (controller.drafts().savePaused() ? "，请核对原操作。" : "，可点击「重试暂存」。"));
        }
        if (check != null && (check.problem().code() == Code.VERSION_CONFLICT
                || check.problem().code() == Code.STRUCTURE_CONFLICT)) {
            if (controller.rebaseReady()) {
                String comparison = controller.rebaseComparisonText();
                if (!comparison.isBlank()) lines.add(comparison);
            } else {
                lines.add("请先「查看当前稿并对照」，确认后再重定基准。");
            }
        }
        return String.join("\n", lines);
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
        if (saveStatus == SaveStatus.SAVING) return "保存中…（仍可继续编辑，稍后按新基准暂存）";
        if (saveStatus == SaveStatus.CHECK) return "需要核对（见下方说明）";
        if (saveStatus == SaveStatus.FAILED) return "保存失败：" + EditorText.describe(controller.state().pendingProblem());
        StringBuilder text = new StringBuilder();
        if (controller.dirty()) text.append("未保存（编辑序号 ").append(controller.sequence()).append("）");
        else if (controller.state().versionNumber() > 0) {
            text.append("已保存 v").append(controller.state().versionNumber()).append("（当前 v")
                    .append(controller.state().currentVersionNumber()).append(" / 共 ")
                    .append(controller.state().versionCount()).append(" 版）");
        } else {
            text.append(controller.readOnly() ? "只读版本" : "新建设定");
        }
        if (controller.hasPendingAck()) text.append("；交付确认失败，请重试确认交付");
        return text.toString();
    }

    private String conflictText(PendingCheck check) {
        String base = describeConflict(check);
        if (check != null && (check.problem().code() == Code.VERSION_CONFLICT
                || check.problem().code() == Code.STRUCTURE_CONFLICT)
                && controller.rebaseReady()) {
            String comparison = controller.rebaseComparisonText();
            if (!comparison.isBlank()) base = base + "\n" + comparison;
        }
        return base;
    }

    /** Describes the CHECK consequence for the actual frozen snapshot (new archive vs existing asset). */
    public static String describeConflict(PendingCheck check) {
        if (check == null) return "";
        Problem problem = check.problem();
        if (problem.code() == Code.DUPLICATE_NAME) {
            StringBuilder text = new StringBuilder("同名资产：");
            for (Ref match : problem.matches()) {
                text.append(EditorText.shortId(match.asset().value())).append(" @ v")
                        .append(EditorText.shortId(match.version().value())).append("  ");
            }
            boolean existing = check.attempt().snapshot() instanceof AssetEdit edit && edit.base() != null;
            if (existing) {
                AssetEdit edit = (AssetEdit) check.attempt().snapshot();
                text.append("\n确认后为原资产 ").append(EditorText.shortId(edit.base().asset().value()))
                        .append(" 追加同名版本（不新建档案）；取消可继续修改。");
            } else {
                text.append("\n确认后新建独立档案（仅新增一版）；取消可继续修改。");
            }
            return text.toString();
        }
        if (problem.code() == Code.VERSION_CONFLICT || problem.code() == Code.STRUCTURE_CONFLICT) {
            StringBuilder text = new StringBuilder("起始版本或引用修订已变：");
            for (Change change : problem.differences()) {
                boolean same = change.seen().equals(change.current());
                text.append(same ? "引用修订变化 " : "")
                        .append(EditorText.shortId(change.seen().version().value())).append(" → ")
                        .append(EditorText.shortId(change.current().version().value())).append("  ");
            }
            text.append("\n本地输入已保留。请先「查看当前稿并对照」，确认后再重定基准；或取消/重载当前版本。");
            return text.toString();
        }
        return EditorText.describe(problem);
    }
}
