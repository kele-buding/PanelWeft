package org.panelweft.editor.ui;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.Change;
import org.panelweft.api.Code;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.model.ChapterDraft;
import org.panelweft.editor.model.NovelEditState;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.NovelEditorController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.Workbench;

/** F05-UI2: chapter order, title/body proofreading, whole-book draft and conflict status. */
public final class NovelEditorPane extends VBox {
    private final NovelEditorController controller;
    private final Workbench workbench;
    private final Label title = Ui.label("", "headline");
    private final Label status = Ui.label("", "subtitle");
    private final Label conflict = Ui.label("", "warning");
    private final Label message = Ui.label("", "hint");
    private final TextField nameField = new TextField();
    private final TextField sourceNoteField = new TextField();
    private final TextField changeNoteField = new TextField();
    private final ListView<ChapterDraft> chapterList = new ListView<>();
    private final TextField chapterTitleField = new TextField();
    private final TextArea bodyArea = new TextArea();
    private final Button addChapter;
    private final Button moveUp;
    private final Button moveDown;
    private final Button cancelReorder;
    private final Button removeChapter;
    private final Button save;
    private final Button confirmDuplicate;
    private final Button rebase;
    private final Button keepM;
    private final Button adoptC;
    private final Button cancelCheck;
    private final Button verify;
    private final Button retryAck;
    private boolean refreshing;

    public NovelEditorPane(NovelEditorController controller, Workbench workbench) {
        this.controller = controller;
        this.workbench = workbench;
        addChapter = Ui.button("新增章节", Icon.PLUS, this::addChapter);
        moveUp = Ui.button("上移", Icon.UP, () -> move(-1));
        moveDown = Ui.button("下移", Icon.DOWN, () -> move(1));
        cancelReorder = Ui.button("取消调序", Icon.UNDO, this::cancelReorder);
        removeChapter = Ui.button("移除", Icon.TRASH, this::removeChapter);
        save = Ui.button("保存", Icon.SAVE, () -> run(controller.save()));
        confirmDuplicate = Ui.button("确认同名并继续", Icon.CHECK, () -> run(controller.confirmDuplicate()));
        rebase = Ui.button("重定基准后继续", Icon.REFRESH, () -> run(controller.rebaseAndSave()));
        keepM = Ui.button("保留组合版 M", Icon.UNDO, this::keepCombinationVersion);
        adoptC = Ui.button("采用章当前版 C", Icon.CHECK, this::adoptCurrentVersion);
        cancelCheck = Ui.button("取消核对", Icon.CLOSE, () -> {
            controller.cancelCheck();
            refresh();
        });
        verify = Ui.button("核对原操作", Icon.CHECK, () -> run(controller.verifyUnknown()));
        retryAck = Ui.button("重试确认交付", Icon.CHECK, () -> run(controller.saves().retryAcknowledge()));
        setSpacing(8);
        nameField.setPromptText("原文名称");
        chapterTitleField.setPromptText("章节标题");
        bodyArea.setWrapText(true);
        bodyArea.setPrefRowCount(12);
        HBox.setHgrow(nameField, Priority.ALWAYS);
        message.setWrapText(true);
        conflict.setWrapText(true);
        conflict.managedProperty().bind(conflict.visibleProperty());
        save.getStyleClass().add("primary");
        nameField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onNameChanged(n); });
        sourceNoteField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onSourceNoteChanged(n); });
        changeNoteField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onChangeNoteChanged(n); });
        chapterTitleField.textProperty().addListener((p, o, n) -> {
            if (refreshing) return;
            ChapterDraft selected = selectedChapter();
            if (selected != null) controller.renameChapter(selected.local(), n);
        });
        bodyArea.textProperty().addListener((p, o, n) -> {
            if (refreshing) return;
            ChapterDraft selected = selectedChapter();
            if (selected != null) controller.editBody(selected.local(), n);
        });
        chapterList.setPrefHeight(190);
        chapterList.setPlaceholder(Ui.label("尚无章节", "muted"));
        chapterList.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(ChapterDraft item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                int index = getIndex() + 1;
                String titleText = item.title().isBlank() ? "（空标题）" : item.title();
                var name = Ui.label(index + " " + titleText, "project-name");
                String bases = item.isNew() ? "新建 · B=null"
                        : "M " + EditorText.shortId(item.baseM() == null ? null : item.baseM().version().value())
                        + " / B " + EditorText.shortId(item.baseB() == null ? null : item.baseB().version().value())
                        + " / C " + EditorText.shortId(item.currentC() == null ? null : item.currentC().version().value());
                var meta = Ui.label(bases + (item.title().isBlank() ? " · 标题不能为空" : ""), "muted");
                setGraphic(new VBox(2, name, meta));
                setText(null);
            }
        });
        chapterList.getSelectionModel().selectedItemProperty().addListener((p, o, n) -> {
            if (!refreshing && n != null) {
                controller.selectChapter(n.local());
                refresh();
            }
        });
        var actions = Ui.toolbar(addChapter, moveUp, moveDown, cancelReorder, removeChapter);
        var saveActions = Ui.toolbar(save, confirmDuplicate, rebase, keepM, adoptC, cancelCheck, verify, retryAck);
        var nameRow = Ui.row(8, Ui.label("原文名称*", "section"), nameField);
        var notes = new VBox(4, Ui.row(8, Ui.label("来源备注", "muted"), sourceNoteField),
                Ui.row(8, Ui.label("变更说明", "muted"), changeNoteField));
        var chapterEditor = new VBox(4, Ui.label("选中章标题*", "section"), chapterTitleField,
                Ui.label("正文（纯文本，保留换行）", "section"), bodyArea);
        var lists = new HBox(12, new VBox(4, Ui.label("章节列表（顺序即保存顺序）", "section"), chapterList, actions),
                chapterEditor);
        HBox.setHgrow(chapterEditor, Priority.ALWAYS);
        HBox.setHgrow(lists.getChildren().get(0), Priority.SOMETIMES);
        getChildren().addAll(title, status, nameRow, notes, lists, saveActions, conflict, message);
        refresh();
    }

    public NovelEditorController controller() { return controller; }

    private ChapterDraft selectedChapter() {
        return controller.state().selectedChapter();
    }

    private void addChapter() {
        var result = controller.addChapter();
        if (result.status() != Status.OK) notify(result.problem());
        refresh();
    }

    private void move(int delta) {
        int index = controller.state().indexOf(controller.state().selectedLocal());
        if (index < 0) return;
        var result = controller.moveChapter(index, index + delta);
        if (result.status() != Status.OK) notify(result.problem());
        refresh();
    }

    private void cancelReorder() {
        var result = controller.cancelReorder();
        if (result.status() != Status.OK) notify(result.problem());
        refresh();
    }

    private void removeChapter() {
        int index = controller.state().indexOf(controller.state().selectedLocal());
        if (index < 0) return;
        ChapterDraft chapter = controller.state().chapters().get(index);
        long sequence = controller.sequence();
        workbench.confirm("移除章节", "从当前编排移除「" + (chapter.title().isBlank() ? "空标题" : chapter.title())
                + "」？章资产、当前指针和历史保留，旧引用不受影响。")
                .whenComplete((answer, error) -> controller.onUi(() -> {
                    if (error != null || answer == null || answer.status() != Status.OK) {
                        workbench.notifyUser("确认失败，已保留章节", Optional.empty());
                        return;
                    }
                    if (!Boolean.TRUE.equals(answer.value())) return;
                    if (sequence != controller.sequence() || !chapter.local().equals(controller.state().selectedLocal())) {
                        workbench.notifyUser("章节或选择已变化，请重新确认", Optional.empty());
                        return;
                    }
                    var result = controller.removeChapter(chapter.local());
                    if (result.status() != Status.OK) notify(result.problem());
                    refresh();
                }));
    }

    private void run(CompletionStage<? extends Result<?>> stage) {
        stage.whenComplete((result, error) -> controller.onUi(() -> {
            if (error != null || result == null) {
                workbench.notifyUser("操作未完成，请保留输入", Optional.empty());
            } else if (result.status() != Status.OK) {
                notify(result.problem());
            }
            refresh();
        }));
        refresh();
    }

    private void keepCombinationVersion() {
        ChapterDraft selected = selectedChapter();
        if (selected == null || selected.isNew()) {
            workbench.notifyUser("请先选择需要保留组合版 M 的已有章节", Optional.empty());
            return;
        }
        run(controller.keepCombinationVersion(selected.local()));
    }

    private void adoptCurrentVersion() {
        ChapterDraft selected = selectedChapter();
        if (selected == null || selected.isNew()) {
            workbench.notifyUser("请先选择需要采用当前版 C 的已有章节", Optional.empty());
            return;
        }
        run(controller.adoptCurrentVersion(selected.local()));
    }

    private void notify(org.panelweft.api.Problem problem) {
        if (problem == null) return;
        workbench.notifyUser(EditorText.describe(problem), Optional.of(problem));
    }

    /** Re-reads controller state into controls. */
    public void refresh() {
        if (refreshing) return;
        refreshing = true;
        try {
            NovelEditState state = controller.state();
            title.setText("原文 · " + (state.assetId() == null ? "新建" : EditorText.shortId(state.assetId().value()))
                    + (state.versionNumber() > 0 ? " · v" + state.versionNumber() + " / 共 " + state.versionCount() + " 版" : ""));
            if (!nameField.getText().equals(state.name())) nameField.setText(state.name());
            if (!sourceNoteField.getText().equals(state.sourceNote())) sourceNoteField.setText(state.sourceNote());
            if (!changeNoteField.getText().equals(state.changeNote())) changeNoteField.setText(state.changeNote());
            boolean editable = !state.readOnly() && state.loaded();
            nameField.setEditable(editable);
            sourceNoteField.setEditable(editable);
            changeNoteField.setEditable(editable);
            chapterList.getItems().setAll(state.chapters());
            ChapterDraft selected = state.selectedChapter();
            if (selected != null) chapterList.getSelectionModel().select(selected);
            boolean hasSelection = selected != null;
            chapterTitleField.setEditable(editable && hasSelection);
            bodyArea.setEditable(editable && hasSelection);
            if (selected == null) {
                if (!chapterTitleField.getText().isEmpty()) chapterTitleField.setText("");
                if (!bodyArea.getText().isEmpty()) bodyArea.setText("");
            } else {
                if (!chapterTitleField.getText().equals(selected.title())) chapterTitleField.setText(selected.title());
                if (!bodyArea.getText().equals(selected.body())) bodyArea.setText(selected.body());
            }
            addChapter.setDisable(!editable);
            removeChapter.setDisable(!editable || !hasSelection);
            int index = state.indexOf(state.selectedLocal());
            moveUp.setDisable(!editable || index <= 0);
            moveDown.setDisable(!editable || index < 0 || index >= state.chapters().size() - 1);
            cancelReorder.setDisable(!editable || !controller.reorderPending());
            status.setText(statusText(state));
            status.getStyleClass().removeAll("subtitle", "error", "warning", "success");
            status.getStyleClass().add(state.saveStatus() == SaveStatus.AWAITING_VERIFY ? "warning"
                    : state.saveStatus() == SaveStatus.FAILED || state.saveStatus() == SaveStatus.CHECK ? "error"
                    : state.saveStatus() == SaveStatus.SAVED ? "success" : "subtitle");
            PendingCheck check = controller.pendingCheck();
            conflict.setText(conflictText(check));
            conflict.setVisible(!conflictText(check).isEmpty());
            save.setDisable(!controller.canSave());
            confirmDuplicate.setVisible(check != null && check.problem().code() == Code.DUPLICATE_NAME);
            confirmDuplicate.setManaged(confirmDuplicate.isVisible());
            boolean versionConflict = check != null && (check.problem().code() == Code.VERSION_CONFLICT
                    || check.problem().code() == Code.STRUCTURE_CONFLICT);
            rebase.setVisible(versionConflict);
            rebase.setManaged(versionConflict);
            keepM.setVisible(versionConflict);
            keepM.setManaged(versionConflict);
            adoptC.setVisible(versionConflict);
            adoptC.setManaged(versionConflict);
            cancelCheck.setVisible(check != null);
            cancelCheck.setManaged(check != null);
            verify.setVisible(controller.hasPendingUnknown());
            verify.setManaged(verify.isVisible());
            retryAck.setVisible(controller.saves().hasPendingAck());
            retryAck.setManaged(retryAck.isVisible());
            retryAck.setDisable(controller.saves().acknowledging());
            message.setText(messageText(state));
        } finally {
            refreshing = false;
        }
    }

    private String statusText(NovelEditState state) {
        if (controller.loadProblem() != null && !state.loaded()) {
            return "加载失败：" + EditorText.describe(controller.loadProblem());
        }
        if (controller.hasPendingUnknown()) return "保存结果待核对：请点击「核对原操作」，不要重复提交";
        if (state.readOnly()) return "历史版本只读显示（非当前原文版本）";
        SaveStatus s = state.saveStatus();
        if (s == SaveStatus.SAVING) return "保存中…";
        if (s == SaveStatus.CHECK) return "需要核对（见下方说明）";
        if (s == SaveStatus.FAILED) return "保存失败：" + EditorText.describe(state.pendingProblem());
        if (s == SaveStatus.AWAITING_VERIFY) return "保存结果待核对";
        if (controller.dirty()) return "未保存（草稿序号 " + controller.sequence() + "）";
        if (state.versionNumber() > 0) {
            return "已保存 v" + state.versionNumber() + "（当前 v" + state.currentVersionNumber()
                    + " / 共 " + state.versionCount() + " 版）";
        }
        return "尚未保存";
    }

    private String messageText(NovelEditState state) {
        if (controller.saves().hasPendingAck()) return "结果已应用，确认交付失败，请重试确认。";
        if (state.baseChanged()) return "整书基准已落后于现行组合：保存前请对照当前版本并明确重定基准，不自动跟随。";
        if (state.unchanged()) return "与原稿一致，未新增版本。";
        return "";
    }

    private String conflictText(PendingCheck check) {
        if (check == null) return "";
        if (check.problem().code() == Code.DUPLICATE_NAME) {
            return "已存在同名资产 " + check.problem().matches().size()
                    + " 项。确认后新建独立原文/章版；取消可继续修改。";
        }
        if (check.problem().code() == Code.VERSION_CONFLICT || check.problem().code() == Code.STRUCTURE_CONFLICT) {
            var text = new StringBuilder("保存未完成：");
            for (Change change : check.problem().differences()) {
                text.append(EditorText.shortId(change.seen().asset().value())).append(" @ ")
                        .append(EditorText.shortId(change.seen().version().value())).append(" → ")
                        .append(EditorText.shortId(change.current().asset().value())).append(" @ ")
                        .append(EditorText.shortId(change.current().version().value())).append("  ");
            }
            text.append("\n本地完整章序与正文已保留。可明确重定基准后继续，或取消/重新载入对照。");
            return text.toString();
        }
        return EditorText.describe(check.problem());
    }
}
