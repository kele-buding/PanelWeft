package org.panelweft.editor.ui;

import java.util.Optional;
import java.util.Set;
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
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.Code;
import org.panelweft.api.Kind;
import org.panelweft.api.Problem;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Use;
import org.panelweft.editor.model.LinkSlot;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ScriptEditState;
import org.panelweft.editor.model.SourceSelection;
import org.panelweft.editor.service.ScriptEditorController;
import org.panelweft.editor.service.ReferencePickerController;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.Workbench;

/** F05-UI3: script fields, exact source selection and exact-version reference list. */
public final class ScriptEditorPane extends VBox {
    private final ScriptEditorController controller;
    private final Workbench workbench;
    private final PreviewLoader previews;
    private final Label title = Ui.label("", "headline");
    private final Label status = Ui.label("", "subtitle");
    private final Label conflict = Ui.label("", "warning");
    private final Label message = Ui.label("", "hint");
    private final Label source = Ui.label("", "section");
    private final TextField nameField = new TextField();
    private final TextArea plotArea = new TextArea();
    private final TextArea actionArea = new TextArea();
    private final TextArea dialogueArea = new TextArea();
    private final TextField sourceNoteField = new TextField();
    private final TextField changeNoteField = new TextField();
    private final ListView<LinkSlot> references = new ListView<>();
    private final Button clearSource = Ui.button("清除来源", Icon.CLOSE, this::clearSource);
    private final Button toggleRemoval = Ui.button("移除/恢复所选引用", Icon.TRASH, this::toggleRemoval);
    private final Button save;
    private final Button confirmDuplicate;
    private final Button rebase = Ui.button("重定基准后继续", Icon.REFRESH, this::rebase);
    private final Button cancelCheck;
    private final Button verify;
    private final Button retryAck;
    private final Button pickNovelSource;
    private final Button pickChapterSource;
    private final Button useChapter;
    private final Button addCharacterRef;
    private final Button addSceneRef;
    private final Button addPropRef;
    private final Button addMaterialRef;
    private final ListView<ChapterEntry> chapterList = new ListView<>();
    private final VBox chapterHost = new VBox(4, Ui.label("选择章节来源", "section"), chapterList);
    private final VBox pickerHost = new VBox(6);
    private ReferencePickerController picker;
    private ReferencePickerPane pickerPane;
    private Ref pendingNovel;
    private Use pickerUse;
    private boolean refreshing;

    public ScriptEditorPane(ScriptEditorController controller, Workbench workbench, PreviewLoader previews) {
        this.controller = controller;
        this.workbench = workbench;
        this.previews = previews;
        save = Ui.button("保存", Icon.SAVE, () -> run(controller.save()));
        confirmDuplicate = Ui.button("确认同名并继续", Icon.CHECK, () -> run(controller.confirmDuplicate()));
        cancelCheck = Ui.button("取消核对", Icon.CLOSE, () -> {
            controller.cancelCheck();
            refresh();
        });
        verify = Ui.button("核对原操作", Icon.CHECK, () -> run(controller.verifyUnknown()));
        retryAck = Ui.button("重试确认交付", Icon.CHECK, () -> run(controller.saves().retryAcknowledge()));
        pickNovelSource = Ui.button("选整部原文…", Icon.BOOK, () -> openSourcePicker(false));
        pickChapterSource = Ui.button("选章来源…", Icon.FILE, () -> openSourcePicker(true));
        useChapter = Ui.button("采用所选章", Icon.CHECK, this::useSelectedChapter);
        addCharacterRef = Ui.button("添加角色引用…", Icon.CHARACTER, () -> openReferencePicker(Use.CHARACTER, Kind.CHARACTER));
        addSceneRef = Ui.button("添加场景引用…", Icon.SCENE, () -> openReferencePicker(Use.SCENE, Kind.SCENE));
        addPropRef = Ui.button("添加道具引用…", Icon.PROP, () -> openReferencePicker(Use.PROP, Kind.PROP));
        addMaterialRef = Ui.button("添加素材引用…", Icon.IMAGE, () -> openReferencePicker(Use.MATERIAL, Kind.IMAGE, Kind.FRAME));
        setSpacing(8);
        nameField.setPromptText("脚本名称");
        plotArea.setWrapText(true);
        plotArea.setPrefRowCount(4);
        actionArea.setWrapText(true);
        actionArea.setPrefRowCount(3);
        dialogueArea.setWrapText(true);
        dialogueArea.setPrefRowCount(4);
        message.setWrapText(true);
        conflict.setWrapText(true);
        conflict.managedProperty().bind(conflict.visibleProperty());
        save.getStyleClass().add("primary");
        nameField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onNameChanged(n); });
        plotArea.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onPlotChanged(n); });
        actionArea.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onActionChanged(n); });
        dialogueArea.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onDialogueChanged(n); });
        sourceNoteField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onSourceNoteChanged(n); });
        changeNoteField.textProperty().addListener((p, o, n) -> { if (!refreshing) controller.onChangeNoteChanged(n); });
        references.setPrefHeight(150);
        references.setPlaceholder(Ui.label("尚无引用", "muted"));
        references.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(LinkSlot item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                String label = item.use() + " · " + (item.displayName().isBlank()
                        ? EditorText.shortId(item.ref().asset().value()) : item.displayName())
                        + " @ " + EditorText.shortId(item.ref().version().value())
                        + (item.versionNumber() > 0 ? " v" + item.versionNumber() : "")
                        + (item.note() == null || item.note().isBlank() ? "" : " · " + item.note())
                        + (item.removalPending() ? " · 待移除" : "");
                setText(label);
            }
        });
        var sourceRow = Ui.row(8, Ui.label("原文来源（具体版本）", "section"), source, clearSource,
                pickNovelSource, pickChapterSource);
        chapterList.setPrefHeight(90);
        chapterHost.getChildren().add(useChapter);
        chapterHost.setVisible(false);
        chapterHost.managedProperty().bind(chapterHost.visibleProperty());
        var refBox = new VBox(4, Ui.label("引用（具体版本；*待保存）", "section"), references, toggleRemoval,
                Ui.toolbar(addCharacterRef, addSceneRef, addPropRef, addMaterialRef), pickerHost);
        var fields = new VBox(4, Ui.label("剧情", "section"), plotArea,
                Ui.label("动作", "section"), actionArea,
                Ui.label("对白", "section"), dialogueArea);
        var left = new VBox(4, Ui.row(8, Ui.label("名称*", "section"), nameField),
                Ui.row(8, Ui.label("来源备注", "muted"), sourceNoteField),
                Ui.row(8, Ui.label("变更说明", "muted"), changeNoteField), fields);
        HBox.setHgrow(left, Priority.ALWAYS);
        var body = new HBox(12, left, refBox);
        HBox.setHgrow(refBox, Priority.SOMETIMES);
        var actions = Ui.toolbar(save, confirmDuplicate, rebase, cancelCheck, verify, retryAck);
        getChildren().addAll(title, status, sourceRow, chapterHost, body, actions, conflict, message);
        refresh();
    }

    public ScriptEditorController controller() { return controller; }

    private void clearSource() {
        var result = controller.clearSource();
        if (result.status() != Status.OK) notify(result.problem());
        refresh();
    }

    private void toggleRemoval() {
        LinkSlot slot = references.getSelectionModel().getSelectedItem();
        if (slot == null) return;
        controller.toggleReferenceRemoval(slot);
        refresh();
    }

    private void openSourcePicker(boolean chapterMode) {
        if (previews == null) return;
        closePicker();
        picker = new ReferencePickerController(controller.session(), controller.queries(), controller.structures(),
                previews, controller.scheduler(), () -> !controller.closed(), this::refresh);
        picker.start(Set.of(Kind.NOVEL), Use.SOURCE);
        pickerPane = new ReferencePickerPane(picker, workbench, ref -> {
            if (chapterMode) loadChapterOptions(ref);
            else chooseWholeNovel(ref);
            closePicker();
        }, this::closePicker);
        pickerHost.getChildren().setAll(pickerPane);
        refresh();
    }

    private void openReferencePicker(Use use, Kind... kinds) {
        if (previews == null) return;
        closePicker();
        pickerUse = use;
        picker = new ReferencePickerController(controller.session(), controller.queries(), controller.structures(),
                previews, controller.scheduler(), () -> !controller.closed(), this::refresh);
        picker.start(Set.of(kinds), use);
        pickerPane = new ReferencePickerPane(picker, workbench, ref -> {
            String display = picker.selectedSummary() == null ? "" : picker.selectedSummary().name();
            long number = picker.selectedVersion() == null ? 0 : picker.selectedVersion().versionNumber();
            Use chosen = pickerUse;
            closePicker();
            controller.addReference(ref, chosen, null, display, number).thenAccept(result ->
                    controller.onUi(() -> {
                        if (result.status() != Status.OK) notify(result.problem());
                        refresh();
                    }));
        }, this::closePicker);
        pickerHost.getChildren().setAll(pickerPane);
        refresh();
    }

    private void chooseWholeNovel(Ref novelRef) {
        controller.chooseWholeNovel(novelRef).thenAccept(result -> controller.onUi(() -> {
            if (result.status() != Status.OK) notify(result.problem());
            refresh();
        }));
    }

    private void loadChapterOptions(Ref novelRef) {
        controller.chapterOptions(novelRef).thenAccept(result -> controller.onUi(() -> {
            if (result.status() != Status.OK) {
                notify(result.problem());
                return;
            }
            pendingNovel = novelRef;
            chapterList.getItems().setAll(result.value());
            chapterHost.setVisible(true);
            refresh();
        }));
    }

    private void useSelectedChapter() {
        ChapterEntry entry = chapterList.getSelectionModel().getSelectedItem();
        if (pendingNovel == null || entry == null) return;
        controller.chooseChapter(pendingNovel, entry.chapter()).thenAccept(result -> controller.onUi(() -> {
            if (result.status() != Status.OK) notify(result.problem());
            else chapterHost.setVisible(false);
            refresh();
        }));
    }

    private void closePicker() {
        if (picker != null) {
            picker.close();
            picker = null;
        }
        pickerPane = null;
        pickerHost.getChildren().clear();
    }

    private void rebase() {
        CompletionStage<Result<org.panelweft.api.Detail>> preview = controller.loadRebasePreview();
        preview.whenComplete((result, error) -> controller.onUi(() -> {
            if (error != null || result == null || result.status() != Status.OK) {
                if (result != null) notify(result.problem());
            } else {
                run(controller.rebaseAndSave());
            }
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

    private void notify(Problem problem) {
        if (problem == null) return;
        workbench.notifyUser(EditorText.describe(problem), Optional.of(problem));
    }

    public void refresh() {
        if (refreshing) return;
        refreshing = true;
        try {
            ScriptEditState state = controller.state();
            title.setText("脚本 · " + (state.assetId() == null ? "新建" : EditorText.shortId(state.assetId().value()))
                    + (state.versionNumber() > 0 ? " · v" + state.versionNumber() + " / 共 " + state.versionCount() + " 版" : ""));
            if (!nameField.getText().equals(state.name())) nameField.setText(state.name());
            if (!plotArea.getText().equals(state.plot())) plotArea.setText(state.plot());
            if (!actionArea.getText().equals(state.action())) actionArea.setText(state.action());
            if (!dialogueArea.getText().equals(state.dialogue())) dialogueArea.setText(state.dialogue());
            if (!sourceNoteField.getText().equals(state.sourceNote())) sourceNoteField.setText(state.sourceNote());
            if (!changeNoteField.getText().equals(state.changeNote())) changeNoteField.setText(state.changeNote());
            boolean editable = !state.readOnly() && state.loaded();
            nameField.setEditable(editable);
            plotArea.setEditable(editable);
            actionArea.setEditable(editable);
            dialogueArea.setEditable(editable);
            sourceNoteField.setEditable(editable);
            changeNoteField.setEditable(editable);
            source.setText(sourceText(state.source()));
            clearSource.setDisable(!editable || state.source().isNone());
            references.getItems().setAll(state.references());
            toggleRemoval.setDisable(!editable);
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
            cancelCheck.setVisible(check != null);
            cancelCheck.setManaged(check != null);
            verify.setVisible(controller.hasPendingUnknown());
            verify.setManaged(verify.isVisible());
            retryAck.setVisible(controller.saves().hasPendingAck());
            retryAck.setManaged(retryAck.isVisible());
            retryAck.setDisable(controller.saves().acknowledging());
            message.setText(messageText(state));
            boolean editableNow = !state.readOnly() && state.loaded();
            pickNovelSource.setDisable(!editableNow);
            pickChapterSource.setDisable(!editableNow);
            addCharacterRef.setDisable(!editableNow);
            addSceneRef.setDisable(!editableNow);
            addPropRef.setDisable(!editableNow);
            addMaterialRef.setDisable(!editableNow);
            useChapter.setDisable(!editableNow);
            if (pickerPane != null) pickerPane.refresh();
        } finally {
            refreshing = false;
        }
    }

    private String sourceText(SourceSelection selection) {
        return switch (selection.mode()) {
            case NONE -> "未选来源";
            case WHOLE_NOVEL -> "整部原文 " + (selection.novelName().isBlank() ? ""
                    : "《" + selection.novelName() + "》") + " @ " + EditorText.shortId(selection.novelRef().version().value());
            case CHAPTER -> "原文 " + (selection.novelName().isBlank() ? ""
                    : "《" + selection.novelName() + "》") + " @ "
                    + EditorText.shortId(selection.novelRef().version().value())
                    + " / 第 " + (selection.chapterIndex() + 1) + " 章 "
                    + (selection.chapterTitle().isBlank() ? "" : selection.chapterTitle())
                    + " @ " + EditorText.shortId(selection.chapterRef().version().value());
        };
    }

    private String statusText(ScriptEditState state) {
        if (controller.loadProblem() != null && !state.loaded()) {
            return "加载失败：" + EditorText.describe(controller.loadProblem());
        }
        if (controller.hasPendingUnknown()) return "保存结果待核对：请点击「核对原操作」，不要重复提交";
        if (state.readOnly()) return "历史版本只读显示（非当前脚本版本）";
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

    private String messageText(ScriptEditState state) {
        if (controller.saves().hasPendingAck()) return "结果已应用，确认交付失败，请重试确认。";
        if (state.source().mode() == SourceSelection.Mode.CHAPTER && !state.sourceVerified()) {
            return "来源章节不存在于所选原文版本（或章序不匹配），请重新选择来源后再保存。";
        }
        if (state.baseChanged()) return "起始版本已变，保存需对照重定基准，不自动跟随当前版。";
        if (state.pendingProblem() != null && state.saveStatus() == SaveStatus.FAILED) {
            return EditorText.describe(state.pendingProblem());
        }
        return "";
    }

    private String conflictText(PendingCheck check) {
        if (check == null) return "";
        if (check.problem().code() == Code.DUPLICATE_NAME) {
            return "已存在同名脚本 " + check.problem().matches().size() + " 项。确认后另存新版本；取消可继续修改。";
        }
        if (check.problem().code() == Code.VERSION_CONFLICT || check.problem().code() == Code.STRUCTURE_CONFLICT) {
            var text = new StringBuilder("保存未完成：");
            for (Change change : check.problem().differences()) {
                text.append(EditorText.shortId(change.seen().asset().value())).append(" @ ")
                        .append(EditorText.shortId(change.seen().version().value())).append(" → ")
                        .append(EditorText.shortId(change.current().asset().value())).append(" @ ")
                        .append(EditorText.shortId(change.current().version().value())).append("  ");
            }
            text.append("\n本地内容已保留。查看当前正式稿后重定基准，或取消核对。");
            return text.toString();
        }
        if (check.problem().code() == Code.REFERENCE_CYCLE) {
            return "引用成环：" + check.problem().cycle().size() + " 个节点，已保留输入，请调整引用后重试。";
        }
        return EditorText.describe(check.problem());
    }
}
