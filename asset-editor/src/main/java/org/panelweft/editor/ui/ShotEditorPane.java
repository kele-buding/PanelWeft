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
import org.panelweft.editor.model.ShotEditState;
import org.panelweft.editor.model.ShotFilterMatch;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.service.ShotEditorController;
import org.panelweft.editor.service.ReferencePickerController;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;
import org.panelweft.ui.Workbench;

/** F05-UI4: whole shot order, per-row content/refs, read-only script filter and conflicts. */
public final class ShotEditorPane extends VBox {
    private final ShotEditorController controller;
    private final Workbench workbench;
    private final PreviewLoader previews;
    private final Label title = Ui.label("", "headline");
    private final Label status = Ui.label("", "subtitle");
    private final Label conflict = Ui.label("", "warning");
    private final Label message = Ui.label("", "hint");
    private final Label filterLabel = Ui.label("未筛选", "muted");
    private final Label filterProblem = Ui.label("", "warning");
    private final ListView<ShotRow> rows = new ListView<>();
    private final TextField nameField = new TextField();
    private final TextArea descriptionArea = new TextArea();
    private final TextArea actionArea = new TextArea();
    private final TextArea dialogueArea = new TextArea();
    private final Label scriptLabel = Ui.label("未关联脚本", "muted");
    private final ListView<LinkSlot> references = new ListView<>();
    private final Button filterSelected = Ui.button("按所选脚本筛选", Icon.FILTER, this::filterBySelectedScript);
    private final Button clearFilter;
    private final Button retryFilter = Ui.button("重试筛选", Icon.REFRESH, this::retryFilter);
    private final Button moveUp = Ui.button("上移", Icon.UP, () -> move(-1));
    private final Button moveDown = Ui.button("下移", Icon.DOWN, () -> move(1));
    private final Button cancelReorder = Ui.button("取消调序", Icon.UNDO, this::cancelReorder);
    private final Button addShot = Ui.button("添加到末尾", Icon.PLUS, this::addShot);
    private final Button clearScript;
    private final Button toggleRemoval = Ui.button("移除/恢复所选引用", Icon.TRASH, this::toggleRemoval);
    private final Button save;
    private final Button confirmDuplicate;
    private final Button reloadAfterConflict;
    private final Button cancelCheck;
    private final Button verify;
    private final Button retryAck;
    private final Button pickScript;
    private final Button addCharacterRef;
    private final Button addSceneRef;
    private final Button addPropRef;
    private final Button addMaterialRef;
    private final VBox pickerHost = new VBox(6);
    private ReferencePickerController picker;
    private ReferencePickerPane pickerPane;
    private Use pickerUse;
    private boolean refreshing;

    public ShotEditorPane(ShotEditorController controller, Workbench workbench, PreviewLoader previews) {
        this.controller = controller;
        this.workbench = workbench;
        this.previews = previews;
        clearFilter = Ui.button("返回全序并重读", Icon.CLOSE, this::returnToFullOrder);
        clearScript = Ui.button("清除脚本关联", Icon.CLOSE,
                () -> run(controller.setScriptRef(selectedLocal(), null)));
        save = Ui.button("保存", Icon.SAVE, () -> run(controller.save()));
        confirmDuplicate = Ui.button("确认同名并继续", Icon.CHECK, () -> run(controller.confirmDuplicate()));
        reloadAfterConflict = Ui.button("重读并查看", Icon.REFRESH, () -> {
            controller.reloadOrderAfterConflict().whenComplete((result, error) -> controller.onUi(() -> {
                if (result != null && result.status() != Status.OK) notify(result.problem());
                refresh();
            }));
        });
        cancelCheck = Ui.button("取消核对", Icon.CLOSE, () -> {
            controller.cancelCheck();
            refresh();
        });
        verify = Ui.button("核对原操作", Icon.CHECK, () -> run(controller.verifyUnknown()));
        retryAck = Ui.button("重试确认交付", Icon.CHECK, () -> run(controller.retryAcknowledge()));
        pickScript = Ui.button("关联脚本…", Icon.SCRIPT, () -> openScriptPicker());
        addCharacterRef = Ui.button("添加角色引用…", Icon.CHARACTER, () -> openReferencePicker(Use.CHARACTER, Kind.CHARACTER));
        addSceneRef = Ui.button("添加场景引用…", Icon.SCENE, () -> openReferencePicker(Use.SCENE, Kind.SCENE));
        addPropRef = Ui.button("添加道具引用…", Icon.PROP, () -> openReferencePicker(Use.PROP, Kind.PROP));
        addMaterialRef = Ui.button("添加素材引用…", Icon.IMAGE, () -> openReferencePicker(Use.MATERIAL, Kind.IMAGE, Kind.FRAME));
        setSpacing(8);
        nameField.setPromptText("分镜名称");
        descriptionArea.setWrapText(true);
        descriptionArea.setPrefRowCount(3);
        actionArea.setWrapText(true);
        actionArea.setPrefRowCount(2);
        dialogueArea.setWrapText(true);
        dialogueArea.setPrefRowCount(3);
        message.setWrapText(true);
        conflict.setWrapText(true);
        conflict.managedProperty().bind(conflict.visibleProperty());
        filterProblem.setWrapText(true);
        filterProblem.managedProperty().bind(filterProblem.visibleProperty());
        save.getStyleClass().add("primary");
        nameField.textProperty().addListener((p, o, n) -> {
            if (!refreshing && selectedLocal() != null) controller.onNameChanged(selectedLocal(), n);
        });
        descriptionArea.textProperty().addListener((p, o, n) -> {
            if (!refreshing && selectedLocal() != null) controller.onDescriptionChanged(selectedLocal(), n);
        });
        actionArea.textProperty().addListener((p, o, n) -> {
            if (!refreshing && selectedLocal() != null) controller.onActionChanged(selectedLocal(), n);
        });
        dialogueArea.textProperty().addListener((p, o, n) -> {
            if (!refreshing && selectedLocal() != null) controller.onDialogueChanged(selectedLocal(), n);
        });
        rows.setPrefHeight(230);
        rows.setPlaceholder(Ui.label("尚无分镜，点击「添加到末尾」新增", "muted"));
        rows.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(ShotRow item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                int index = getIndex() + 1;
                String name = item.name().isBlank() ? "（空名称）" : item.name();
                String tags = (item.isNew() ? "新建*" : item.dirty() ? "未保存" : "已保存")
                        + (item.blank() ? " · 待补充" : "");
                var nameLabel = Ui.label(index + " " + name, "project-name");
                var meta = Ui.label(tags, "muted");
                setGraphic(new VBox(2, nameLabel, meta));
                setText(null);
            }
        });
        rows.getSelectionModel().selectedItemProperty().addListener((p, o, n) -> {
            if (!refreshing && n != null && !n.local().equals(controller.state().selectedLocal())) {
                controller.selectRow(n.local());
                refresh();
            }
        });
        references.setPrefHeight(110);
        references.setPlaceholder(Ui.label("尚无引用", "muted"));
        references.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(LinkSlot item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); return; }
                setText(item.use() + " · " + (item.displayName().isBlank()
                        ? EditorText.shortId(item.ref().asset().value()) : item.displayName())
                        + " @ " + EditorText.shortId(item.ref().version().value())
                        + (item.removalPending() ? " · 待移除" : ""));
            }
        });
        var filterBar = Ui.toolbar(Ui.label("筛选脚本：", "section"), filterLabel, filterSelected, retryFilter,
                clearFilter);
        var orderActions = Ui.toolbar(moveUp, moveDown, cancelReorder, addShot);
        var left = new VBox(4, Ui.label("分镜顺序（选中保持；筛选后只读）", "section"), rows, orderActions);
        var right = new VBox(4, Ui.row(8, Ui.label("名称*", "section"), nameField),
                Ui.label("画面描述", "section"), descriptionArea,
                Ui.label("动作", "section"), actionArea,
                Ui.label("对白", "section"), dialogueArea,
                Ui.row(8, Ui.label("关联脚本版本", "section"), scriptLabel, clearScript, pickScript),
                Ui.label("引用（具体版本）", "section"), references, toggleRemoval,
                Ui.toolbar(addCharacterRef, addSceneRef, addPropRef, addMaterialRef), pickerHost);
        HBox.setHgrow(right, Priority.ALWAYS);
        var body = new HBox(12, left, right);
        HBox.setHgrow(left, Priority.SOMETIMES);
        var actions = Ui.toolbar(save, confirmDuplicate, reloadAfterConflict, cancelCheck, verify, retryAck);
        getChildren().addAll(title, status, filterBar, filterProblem, body, actions, conflict, message);
        refresh();
    }

    public ShotEditorController controller() { return controller; }

    private org.panelweft.api.DraftId selectedLocal() {
        return controller.state().selectedLocal();
    }

    private void move(int delta) {
        var local = selectedLocal();
        if (local == null) return;
        int index = controller.state().indexOf(local);
        var result = controller.moveUnfiltered(index, index + delta);
        if (result.status() != Status.OK) notify(result.problem());
        refresh();
    }

    private void cancelReorder() {
        var result = controller.cancelReorder();
        if (result.status() != Status.OK) notify(result.problem());
        refresh();
    }

    private void addShot() {
        var result = controller.addShot();
        if (result.status() != Status.OK) notify(result.problem());
        refresh();
    }

    private void filterBySelectedScript() {
        ShotRow row = controller.state().selectedRow();
        if (row == null || row.scriptRef() == null) {
            workbench.notifyUser("所选分镜尚未关联脚本版本", Optional.empty());
            return;
        }
        var stage = controller.setFilterScript(row.scriptRef());
        stage.whenComplete((result, error) -> controller.onUi(() -> {
            if (result != null && result.status() != Status.OK) notify(result.problem());
            refresh();
        }));
        refresh();
    }

    private void retryFilter() {
        controller.retryFilter().whenComplete((result, error) -> controller.onUi(() -> {
            if (error != null || result == null) {
                workbench.notifyUser("筛选重读未完成，请稍后重试", Optional.empty());
            } else if (result.status() != Status.OK) {
                notify(result.problem());
            }
            refresh();
        }));
        refresh();
    }

    private void returnToFullOrder() {
        controller.returnToFullOrder().whenComplete((result, error) -> controller.onUi(() -> {
            if (error != null || result == null) {
                workbench.notifyUser("重读顺序未完成，请稍后重试", Optional.empty());
            } else if (result.status() != Status.OK) {
                notify(result.problem());
            }
            refresh();
        }));
        refresh();
    }

    private void toggleRemoval() {
        LinkSlot slot = references.getSelectionModel().getSelectedItem();
        if (slot == null || selectedLocal() == null) return;
        controller.toggleReferenceRemoval(selectedLocal(), slot);
        refresh();
    }

    private void openScriptPicker() {
        if (previews == null || selectedLocal() == null) return;
        closePicker();
        picker = new ReferencePickerController(controller.session(), controller.queries(), controller.structures(),
                previews, controller.scheduler(), () -> !controller.closed(), this::refresh);
        picker.start(Set.of(Kind.SCRIPT), Use.SCRIPT);
        pickerPane = new ReferencePickerPane(picker, workbench, ref -> {
            closePicker();
            controller.setScriptRef(selectedLocal(), ref).thenAccept(result -> controller.onUi(() -> {
                if (result.status() != Status.OK) notify(result.problem());
                refresh();
            }));
        }, this::closePicker);
        pickerHost.getChildren().setAll(pickerPane);
        refresh();
    }

    private void openReferencePicker(Use use, Kind... kinds) {
        if (previews == null || selectedLocal() == null) return;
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
            controller.addReference(selectedLocal(), ref, chosen, null, display, number).thenAccept(result ->
                    controller.onUi(() -> {
                        if (result.status() != Status.OK) notify(result.problem());
                        refresh();
                    }));
        }, this::closePicker);
        pickerHost.getChildren().setAll(pickerPane);
        refresh();
    }

    private void closePicker() {
        if (picker != null) {
            picker.close();
            picker = null;
        }
        pickerPane = null;
        pickerHost.getChildren().clear();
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
            ShotEditState state = controller.state();
            title.setText("分镜 · 顺序修订 r" + state.orderRevision()
                    + (controller.dirty() ? " · 未保存" : " · 已保存"));
            boolean editable = !state.readOnly() && state.loaded() && !state.filterActive();
            rows.getItems().setAll(state.visibleRows());
            ShotRow selected = state.selectedRow();
            if (selected != null && state.visibleRows().contains(selected)) {
                rows.getSelectionModel().select(selected);
            }
            if (selected == null) {
                if (!nameField.getText().isEmpty()) nameField.setText("");
                if (!descriptionArea.getText().isEmpty()) descriptionArea.setText("");
                if (!actionArea.getText().isEmpty()) actionArea.setText("");
                if (!dialogueArea.getText().isEmpty()) dialogueArea.setText("");
                references.getItems().clear();
                scriptLabel.setText("未关联脚本");
            } else {
                if (!nameField.getText().equals(selected.name())) nameField.setText(selected.name());
                if (!descriptionArea.getText().equals(selected.description())) descriptionArea.setText(selected.description());
                if (!actionArea.getText().equals(selected.action())) actionArea.setText(selected.action());
                if (!dialogueArea.getText().equals(selected.dialogue())) dialogueArea.setText(selected.dialogue());
                references.getItems().setAll(selected.references());
                scriptLabel.setText(selected.scriptRef() == null ? "未关联脚本"
                        : "脚本 @ " + EditorText.shortId(selected.scriptRef().version().value()));
            }
            nameField.setEditable(editable && selected != null);
            descriptionArea.setEditable(editable && selected != null);
            actionArea.setEditable(editable && selected != null);
            dialogueArea.setEditable(editable && selected != null);
            clearScript.setDisable(!editable || selected == null || selected.scriptRef() == null);
            toggleRemoval.setDisable(!editable || selected == null);
            moveUp.setDisable(!editable || selected == null || state.indexOf(selected.local()) <= 0);
            moveDown.setDisable(!editable || selected == null
                    || state.indexOf(selected.local()) >= state.rows().size() - 1);
            cancelReorder.setDisable(!editable || !controller.reorderPending());
            addShot.setDisable(!editable);
            filterSelected.setDisable(state.selectedRow() == null || state.selectedRow().scriptRef() == null
                    || state.filterLoading());
            retryFilter.setVisible(state.filterActive() && state.filterProblem() != null);
            retryFilter.setManaged(retryFilter.isVisible());
            retryFilter.setDisable(state.filterLoading() || !state.filterActive());
            clearFilter.setDisable(!state.filterActive());
            filterLabel.setText(state.filterActive()
                    ? "脚本 @ " + EditorText.shortId(state.filterScript().version().value())
                    + (state.filterLoading() ? "（正在核对…）"
                    : state.filterMatch() != null ? "（命中 " + state.filterMatch().matches().size() + " 格）" : "")
                    : "未筛选");
            filterProblem.setText(state.filterProblem() == null ? "" : EditorText.describe(state.filterProblem()));
            filterProblem.setVisible(state.filterProblem() != null);
            status.setText(statusText(state));
            status.getStyleClass().removeAll("subtitle", "error", "warning", "success");
            status.getStyleClass().add(state.saveStatus() == SaveStatus.AWAITING_VERIFY ? "warning"
                    : state.saveStatus() == SaveStatus.FAILED || state.saveStatus() == SaveStatus.CHECK ? "error"
                    : state.saveStatus() == SaveStatus.SAVED ? "success" : "subtitle");
            PendingCheck check = controller.pendingCheck();
            conflict.setText(conflictText(check, state));
            conflict.setVisible(!conflictText(check, state).isEmpty());
            save.setDisable(!controller.canSave());
            // Filtered view is read-only: hide write entries; the command layer also refuses them.
            save.setVisible(!state.filterActive());
            save.setManaged(!state.filterActive());
            moveUp.setVisible(!state.filterActive());
            moveUp.setManaged(!state.filterActive());
            moveDown.setVisible(!state.filterActive());
            moveDown.setManaged(!state.filterActive());
            cancelReorder.setVisible(!state.filterActive());
            cancelReorder.setManaged(!state.filterActive());
            addShot.setVisible(!state.filterActive());
            addShot.setManaged(!state.filterActive());
            confirmDuplicate.setVisible(check != null && check.problem().code() == Code.DUPLICATE_NAME);
            confirmDuplicate.setManaged(confirmDuplicate.isVisible());
            boolean structureConflict = check != null && (check.problem().code() == Code.STRUCTURE_CONFLICT
                    || check.problem().code() == Code.VERSION_CONFLICT);
            reloadAfterConflict.setVisible(structureConflict);
            reloadAfterConflict.setManaged(structureConflict);
            cancelCheck.setVisible(check != null);
            cancelCheck.setManaged(check != null);
            verify.setVisible(controller.hasPendingUnknown());
            verify.setManaged(verify.isVisible());
            retryAck.setVisible(controller.saves().hasPendingAck());
            retryAck.setManaged(retryAck.isVisible());
            retryAck.setDisable(controller.saves().acknowledging());
            message.setText(messageText(state));
            boolean editableNow = !state.readOnly() && state.loaded() && !state.filterActive() && selected != null;
            pickScript.setDisable(!editableNow);
            addCharacterRef.setDisable(!editableNow);
            addSceneRef.setDisable(!editableNow);
            addPropRef.setDisable(!editableNow);
            addMaterialRef.setDisable(!editableNow);
            if (pickerPane != null) pickerPane.refresh();
        } finally {
            refreshing = false;
        }
    }

    private String statusText(ShotEditState state) {
        if (controller.loadProblem() != null && !state.loaded()) {
            return "加载失败：" + EditorText.describe(controller.loadProblem());
        }
        if (controller.hasPendingUnknown()) return "保存结果待核对：请点击「核对原操作」，不要重复提交";
        if (state.readOnly()) return "历史版本只读显示";
        if (state.filterActive()) return "筛选中只读：清除筛选后在全序调整";
        if (state.stale()) return "顺序依据已变化：请重读后调整";
        SaveStatus s = state.saveStatus();
        if (s == SaveStatus.SAVING) return "保存中…";
        if (s == SaveStatus.CHECK) return "需要核对（见下方说明）";
        if (s == SaveStatus.FAILED) return "保存失败：" + EditorText.describe(state.pendingProblem());
        if (s == SaveStatus.AWAITING_VERIFY) return "保存结果待核对";
        if (controller.dirty()) return "未保存（草稿序号 " + controller.sequence() + "）";
        return "已保存（顺序修订 r" + state.orderRevision() + "）";
    }

    private String messageText(ShotEditState state) {
        if (controller.saves().hasPendingAck()) return "结果已应用，确认交付失败，请重试确认。";
        if (state.filterActive()) return "筛选仅显示引用所选脚本确切版本的分镜，不写入任何顺序或草稿。";
        if (state.selectedRow() != null && state.selectedRow().blank()) return "所选分镜正文待补充（仍可保存）。";
        if (state.pendingProblem() != null && state.saveStatus() == SaveStatus.FAILED) {
            return EditorText.describe(state.pendingProblem());
        }
        return "";
    }

    private String conflictText(PendingCheck check, ShotEditState state) {
        if (check == null) return "";
        if (check.problem().code() == Code.DUPLICATE_NAME) {
            return "已存在同名分镜 " + check.problem().matches().size() + " 项。确认后继续保存；取消可继续修改。";
        }
        if (check.problem().code() == Code.STRUCTURE_CONFLICT || check.problem().code() == Code.VERSION_CONFLICT) {
            return "结构冲突：顺序或脚本归属已变，本次整单未写入。本地顺序与选中已保留；请重读并查看，再决定是否重新保存。";
        }
        if (check.problem().code() == Code.REFERENCE_CYCLE) {
            return "引用成环：" + check.problem().cycle().size() + " 个节点，已保留输入，请调整引用后重试。";
        }
        return EditorText.describe(check.problem());
    }
}
