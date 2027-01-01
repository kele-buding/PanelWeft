package org.panelweft.generation.page;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;
import javafx.util.StringConverter;

import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Kind;
import org.panelweft.api.Layout;
import org.panelweft.api.OperationId;
import org.panelweft.api.PageEdit;
import org.panelweft.api.PageLayout;
import org.panelweft.api.PageOrder;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Position;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Slot;
import org.panelweft.api.Status;
import org.panelweft.api.Swap;
import org.panelweft.api.Unit;
import org.panelweft.generation.plan.PlanPageWrites;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.ReceiptDelivery;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/**
 * The B page editor tab. It owns only view state; page, order and draft data stay in Core.
 * Service calls run asynchronously and every response is checked against the load/preview token
 * before it can change the form or preview.
 */
public final class PageTab implements WorkspaceTab {
    private static final PageRenderProfile PROFILE =
            new PageRenderProfile(1200, 1700, 60, 20, 70, "#fafbfc", 32, 150);
    private static final double PREVIEW_SCALE = 0.42;
    private static final String CHANGED_PAGE = "当前页版已变化，已保留原页稿，请先核对版本";

    private final PageEditService service;
    private final AssetQueryService queries;
    private final PagePreviewLoader previewLoader;
    private final Workbench workbench;
    private final BorderPane root = new BorderPane();
    private final TextField nameField = new TextField();
    private final ComboBox<Layout> layoutBox = new ComboBox<>();
    private final VBox slotBox = new VBox(8);
    private final ScrollPane slots = new ScrollPane(slotBox);
    private final Label slotHeading = new Label("画格");
    private final Map<Position, VBox> slotRows = new EnumMap<>(Position.class);
    private final Map<Position, Rectangle> slotOutlines = new EnumMap<>(Position.class);
    private final VBox statusBox = new VBox(4);
    private final Label status = new Label();
    private final Label previewStatus = new Label();
    private final Pane pagePane = new Pane();
    private final Label version = Ui.label("", "muted");
    private final PauseTransition pause;
    private final PauseTransition continuous;
    private final PageTools tools;
    private final FlowPane actions = new FlowPane(6, 6);
    private final Button replace = new Button("逐格换图…");
    private final Button order = new Button("页序…");
    private final Button export = new Button("导出 PNG…");
    private final Button reviewCommandButton = new Button("核对原提交");
    private final PlanPageWrites planWrites;
    private PageCommandDelivery delivery;
    private boolean checkingCommand;
    private Draft otherDraft;
    private boolean inDialog;
    private boolean discarding;
    private long confirmedDiscard = -1;
    private final Button draftButton = new Button("暂存草稿");
    private final Button saveButton = new Button("保存页稿");
    private final Button reconcileButton = new Button("核对原保存");
    private final Button reviewOrderButton = new Button("重新核对页序");
    private final Button undoButton = new Button("撤销");
    private final Button redoButton = new Button("重做");
    private final List<Button> slotButtons = new ArrayList<>();
    private final PageEditHistory history = new PageEditHistory();

    private final boolean openedNew;
    private Location location;
    private PageEditing editing;
    private long loadGeneration;
    private long currentRead;
    private long previewGeneration;
    private boolean loading;
    private boolean savingDraft;
    private boolean saving;
    private boolean updatingFields;
    private boolean disposed;
    private Runnable changed;
    private boolean discarded;
    private PageSubmission pending;

    PageTab(Location target, PageEditService service, AssetQueryService queries,
            ResourceService resources, Workbench workbench, PageTools tools,
            long pauseMillis, long continuousMillis, PlanPageWrites planWrites) {
        this.planWrites = planWrites;
        this.tools = tools;
        pause = new PauseTransition(Duration.millis(pauseMillis));
        continuous = new PauseTransition(Duration.millis(continuousMillis));
        pause.setOnFinished(e -> autoStore());
        continuous.setOnFinished(e -> autoStore());
        this.location = target;
        openedNew = target.asset() == null && target.exact() == null && target.draft() == null;
        this.service = service;
        this.queries = queries;
        this.previewLoader = new PagePreviewLoader(queries, resources);
        this.workbench = workbench;
        build();
        load(target);
    }

    private void build() {
        nameField.setId("page-name");
        layoutBox.setId("page-layout");
        version.setId("page-version");
        draftButton.setId("page-draft");
        saveButton.setId("page-save");
        reviewOrderButton.setId("page-review-order");
        undoButton.setId("page-undo");
        redoButton.setId("page-redo");
        nameField.setPromptText("页面名称");
        nameField.setMinWidth(66);
        layoutBox.setConverter(new StringConverter<>() {
            @Override public String toString(Layout value) {
                return value == Layout.SINGLE ? "单格" : "上下双格";
            }
            @Override public Layout fromString(String value) { throw new UnsupportedOperationException(); }
        });
        HBox.setHgrow(nameField, Priority.ALWAYS);
        layoutBox.getItems().setAll(Layout.values());
        layoutBox.setPrefWidth(130);
        nameField.textProperty().addListener((observed, oldValue, newValue) ->
                onNameChanged(newValue));
        layoutBox.valueProperty().addListener((observed, oldValue, newValue) -> {
            if (newValue != null) onLayoutSelected(newValue);
        });
        draftButton.setOnAction(event -> storeDraft());
        saveButton.setOnAction(event -> execute(TabAction.SAVE));
        reconcileButton.setOnAction(event -> reconcilePending());
        reviewOrderButton.setOnAction(event -> reviewOrder());
        undoButton.setOnAction(event -> execute(TabAction.UNDO));
        redoButton.setOnAction(event -> execute(TabAction.REDO));
        saveButton.getStyleClass().add("primary");
        var bar = Ui.row(6, new Label("页名"), nameField, layoutBox);
        actions.getChildren().addAll(undoButton, redoButton, draftButton, saveButton, reconcileButton,
                reviewOrderButton);
        if (tools != null) {
            replace.setId("page-swap");
            order.setId("page-order");
            export.setId("page-export");
            reviewCommandButton.setId("page-review-command");
            reviewCommandButton.setOnAction(e -> reviewCommand());
            replace.setOnAction(e -> startCommand(true));
            order.setOnAction(e -> startCommand(false));
            export.setOnAction(e -> withDialog(() -> ExportDialog.show(root, location.session(),
                    tools.preflight(), tools.exports(), PROFILE)));
            actions.getChildren().addAll(replace, order, export, reviewCommandButton);
        }
        actions.setPrefWrapLength(340);

        slotBox.setPrefWidth(178);
        slotBox.setMinWidth(118);
        slotBox.setPadding(new Insets(0, 0, 0, 12));

        pagePane.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        pagePane.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        pagePane.setStyle("-fx-background-color: " + PROFILE.background()
                + "; -fx-border-color: #c6ccd6;");
        var paper = new Group(pagePane);
        var center = new StackPane(paper);
        center.setMinSize(0, 0);
        // Keep the entire sheet visible in compact workbench layouts.
        var fit = javafx.beans.binding.Bindings.createDoubleBinding(() -> Math.max(0.01, Math.min(1,
                Math.min((center.getWidth() - 12) / (PROFILE.width() * PREVIEW_SCALE),
                        (center.getHeight() - 12) / (PROFILE.height() * PREVIEW_SCALE)))),
                center.widthProperty(), center.heightProperty());
        pagePane.scaleXProperty().bind(fit);
        pagePane.scaleYProperty().bind(fit);

        status.setWrapText(true);
        previewStatus.setWrapText(true);
        previewStatus.getStyleClass().add("muted");
        statusBox.getChildren().addAll(status, previewStatus);

        root.setTop(new VBox(6, version, bar, actions));
        root.setCenter(center);
        slots.setId("page-slots");
        slotHeading.setId("page-slot-heading");
        slotHeading.setWrapText(true);
        slots.setFitToWidth(true);
        slots.setPrefWidth(178);
        slots.setMinWidth(140);
        root.setRight(slots);
        root.widthProperty().addListener((obs, previous, width) -> {
            slots.setPrefWidth(width.doubleValue() < 480 ? 142 : 178);
            if (width.doubleValue() < 325 && root.getRight() != null) {
                root.setRight(null);
                slots.setPrefHeight(120);
                statusBox.getChildren().addFirst(slots);
            } else if (width.doubleValue() >= 325 && root.getRight() == null) {
                statusBox.getChildren().remove(slots);
                root.setRight(slots);
            }
        });
        root.setBottom(statusBox);
        root.setPadding(new Insets(12));
        updateControls();
    }

    private void withDialog(Runnable show) {
        if (disposed || inDialog || delivery != null || saving || savingDraft || pending != null || loading) return;
        inDialog = true;
        updateControls();
        try {
            show.run();
        } finally {
            inDialog = false;
            if (!disposed) {
                updateControls();
                if (dirty()) scheduleAutosave();
            }
        }
    }

    private void startCommand(boolean swap) {
        if (disposed || inDialog || delivery != null || saving || savingDraft || pending != null || loading) return;
        if (swap && dirty() && editing.preservesArtwork()) {
            status.setText("请先保存版式与页名，再逐格换图");
            return;
        }
        Ref base = swap ? (otherDraft == null ? editing.base() : otherDraft.head().base()) : null;
        var asset = swap ? base.asset() : null;
        var receiver = new PageCommandDelivery(location.session(), tools, planWrites, null);
        delivery = receiver;
        stopAutosave();
        status.setText("正在检查项目待核对操作…");
        updateControls();
        receiver.discover(asset).thenAcceptAsync(found -> {
            if (!owns(receiver)) return;
            if (found.status() != Status.OK) {
                if (swap && planWrites != null && found.problem().code() == Code.STATE_CONFLICT) {
                    reviewPlanHistory(receiver, base, found.problem().message());
                    return;
                }
                status.setText(found.problem().message());
            } else if (found.value().isPresent()) {
                status.setText(receiver.restore(found.value().get())
                        ? "项目中有尚未交付的操作，请先核对原提交。" : "已有未决提交，请在原页签核对。");
            } else if (PageCommand.busy(receiver.session, asset)) {
                status.setText("已有未决提交，请在原页签核对。");
            } else {
                status.setText("");
                inDialog = true;
                try {
                    var draft = otherDraft == null ? null : otherDraft.head().id();
                    if (!swap) {
                        PageOrderDialog.show(root, receiver, queries, draft);
                    } else if (!dirty() || Ui.confirmation(root.getScene().getWindow(), "核对在途修改",
                            "正式页已保存。请在逐格换图中重新确认画格。换图成功后将采用确认的正式格位，保留未保存的页名。")
                            .showAndWait().filter(javafx.scene.control.ButtonType.YES::equals).isPresent()) {
                        ReplacementDialog.show(root, receiver, base, location.position(), location.step(),
                                queries, draft, previewLoader);
                    }
                } finally {
                    inDialog = false;
                }
                if (!owns(receiver)) return;
                if (receiver.pending()) {
                    if (receiver.terminal() != null) {
                        applyCommand(receiver);
                        return;
                    }
                    status.setText("提交结果尚未确认，原操作已保留在本页签。请核对原提交，勿重复提交。");
                }
            }
            if (!receiver.pending()) releaseCommand();
            else updateControls();
        }, Platform::runLater);
    }

    /** Core closes plan handoff on DONE. Never bind this history to the ordinary editor's draft. */
    private void reviewPlanHistory(PageCommandDelivery receiver, Ref base, String fallback) {
        checkingCommand = true;
        planWrites.reviewHistory(base.asset()).whenCompleteAsync((result, error) -> {
            if (!owns(receiver)) return;
            if (error != null || result == null || result.status() != Status.OK) {
                status.setText(fallback);
                releaseCommand();
                return;
            }
            var history = result.value();
            inDialog = true;
            workbench.confirm("确认失败结果", PlanPageTab.failureDescription(history)).whenCompleteAsync((answer, ex) -> {
                inDialog = false;
                if (!owns(receiver)) return;
                if (ex != null || answer == null || answer.status() != Status.OK || !answer.value()) {
                    status.setText("原换图仍待确认，可再次点击逐格换图核对。");
                    releaseCommand();
                    return;
                }
                planWrites.confirmHistory(history).whenCompleteAsync((ack, failure) -> {
                    if (!owns(receiver)) return;
                    status.setText(failure == null && ack != null && ack.status() == Status.OK
                            ? "原换图失败结果已确认，未修改当前计划。可继续逐格换图。"
                            : "交付确认失败，请再次点击逐格换图重试确认。");
                    releaseCommand();
                }, Platform::runLater);
            }, Platform::runLater);
        }, Platform::runLater);
    }

    private boolean owns(PageCommandDelivery receiver) {
        return !disposed && delivery == receiver && receiver.session.equals(location.session());
    }

    private void reviewCommand() {
        var receiver = delivery;
        if (receiver == null || !receiver.pending() || checkingCommand || inDialog || disposed) return;
        checkingCommand = true;
        updateControls();
        if (receiver.terminal() != null) {
            applyCommand(receiver);
            return;
        }
        status.setText("正在核对原提交…");
        receiver.lookup().whenCompleteAsync((reply, error) -> {
            if (!owns(receiver)) return;
            if (error != null || reply == null || receiver.accept(reply, true).status() == Status.UNKNOWN) {
                checkingCommand = false;
                status.setText("暂时无法核实结果，已保留原操作，请稍后继续核对。");
                updateControls();
                return;
            }
            applyCommand(receiver);
        }, Platform::runLater);
    }

    private void applyCommand(PageCommandDelivery receiver) {
        checkingCommand = true;
        updateControls();
        var result = receiver.terminal();
        if (receiver.displayed() || result.status() != Status.OK) {
            if (result.status() != Status.OK) status.setText(result.problem().message() + " 已保留原草稿，请重新核对。");
            acknowledgeCommand(receiver);
        } else if (receiver.swap()) {
            var binding = result.value().versions().getFirst();
            var saved = binding.saved();
            service.readPage(new Query(receiver.session, UUID.randomUUID()), saved).thenAcceptAsync(read -> {
                if (!owns(receiver)) return;
                if (read.status() != Status.OK || read.value().info().versionNumber() != binding.versionNumber()) {
                    checkingCommand = false;
                    status.setText("换图已提交，未能核实新页版。已保留原稿，请重试核对。");
                    updateControls();
                    return;
                }
                var detail = read.value();
                boolean keepInput = dirty();
                boolean current = saved.equals(detail.info().current());
                if (current && receiver.sameDraft(otherDraft) && (!keepInput || !receiver.restored())) {
                    var coordinator = keepInput ? editing.drafts() : new PageDraftCoordinator(tools.drafts(),
                            new DraftId(UUID.randomUUID()), receiver.session, PageEdit.class, false);
                    editing = new PageEditing(receiver.session, saved, null, detail.linkRevision(), null,
                            keepInput ? editing.name() : detail.name(), (PageLayout) detail.content(), coordinator,
                            detail, keepInput ? editing.sourceNote() : null, keepInput ? editing.changeNote() : null);
                    otherDraft = null;
                    history.clear();
                    rememberSavedLocation();
                    applyFormFields();
                    if (keepInput) markEdited();
                    updateSlots();
                    refreshPreview();
                }
                status.setText("换图已核实，正式页版 V" + binding.versionNumber()
                        + (!current ? "。已有更新版本，请重新打开当前页核对。" : "")
                        + (keepInput ? "。当前未保存输入已保留。" : ""));
                acknowledgeCommand(receiver);
            }, Platform::runLater);
        } else {
            long revision = result.value().structureRevision();
            if (!receiver.sameDraft(otherDraft) || editing != null && (editing.base() != null || dirty())) {
                status.setText("已核实原页序提交，回执修订为 " + revision);
                acknowledgeCommand(receiver);
                return;
            }
            // Refresh a blank form only after the authoritative order is readable. Retain the
            // previous draft and retry the binding, never the write, if that read fails.
            var fresh = new Location(View.PAGE, receiver.session, null, null, null, null,
                    null, null, null, null, null, null);
            service.open(fresh).thenAcceptAsync(read -> {
                if (!owns(receiver)) return;
                if (read.status() != Status.OK || read.value().orderRevision() < revision) {
                    checkingCommand = false;
                    status.setText("页序已提交，尚未读到最新页序，请重试核对。");
                    updateControls();
                    return;
                }
                editing = read.value();
                otherDraft = null;
                history.clear();
                rememberDraft(fresh);
                applyFormFields();
                updateSlots();
                refreshPreview();
                status.setText("已核实原页序提交，当前正式修订为 " + editing.orderRevision());
                acknowledgeCommand(receiver);
            }, Platform::runLater);
        }
    }

    private void acknowledgeCommand(PageCommandDelivery receiver) {
        receiver.acknowledge().whenCompleteAsync((ok, error) -> {
            if (!owns(receiver)) return;
            if (Boolean.TRUE.equals(ok)) {
                releaseCommand();
                autoStore();
            } else {
                checkingCommand = false;
                status.setText("已核实结果，交付确认未完成。请重试确认，原操作不会重发。");
                updateControls();
            }
        }, Platform::runLater);
    }

    private void releaseCommand() {
        delivery = null;
        checkingCommand = false;
        updateControls();
        if (dirty()) scheduleAutosave();
    }

    private void load(Location target) {
        location = target;
        otherDraft = null;
        long generation = ++loadGeneration;
        long preview = ++previewGeneration;
        loading = true;
        editing = null;
        history.clear();
        pending = null;
        stopAutosave();
        discarded = false;
        status.setText("正在读取页稿…");
        previewStatus.setText("");
        pagePane.getChildren().clear();
        slotOutlines.clear();
        slotRows.clear();
        slotButtons.clear();
        slotBox.getChildren().clear();
        updateControls();
        if (tools != null && target.draft() != null) {
            var query = new Query(target.session(), UUID.randomUUID());
            PageBatches.safe(() -> tools.drafts().read(query, target.draft()), "草稿读取失败")
                    .thenAcceptAsync(reply -> {
                        if (generation != loadGeneration || disposed) return;
                        if (reply.status() != Status.OK || reply.value().isEmpty()) {
                            loading = false;
                            status.setText(reply.status() == Status.OK ? "指定草稿不存在" : reply.problem().message());
                            updateControls();
                            return;
                        }
                        var draft = reply.value().get();
                        if (draft.edit() instanceof Swap || draft.edit() instanceof PageOrder) {
                            showOtherDraft(target, draft);
                        } else {
                            openForm(generation, preview, service.openDraft(target, query, draft));
                        }
                    }, Platform::runLater);
            return;
        }
        openForm(generation, preview, service.open(target));
    }

    private void showOtherDraft(Location target, Draft draft) {
        loading = false;
        Ref page = draft.edit() instanceof Swap change ? change.page() : null;
        if (!draft.head().id().equals(target.draft()) || draft.head().kind() != Kind.PAGE
                || !java.util.Objects.equals(page, draft.head().base())
                || target.asset() != null && (page == null || !page.asset().equals(target.asset()))
                || target.exact() != null && !target.exact().equals(page)
                || page == null && target.step() != null) {
            status.setText("草稿与指定页面不符");
        } else {
            otherDraft = draft;
            version.setText(page == null ? "页序草稿" : "换图草稿");
            status.setText(page == null ? "打开页序核对已暂存的顺序" : "打开逐格换图核对已暂存的选择");
        }
        updateControls();
    }

    private void openForm(long generation, long preview, CompletionStage<Result<PageEditing>> opened) {
        opened.whenComplete((result, failure) -> onFx(() -> {
            if (generation != loadGeneration || preview != previewGeneration || disposed) return;
            loading = false;
            if (failure != null || result == null || result.status() != Status.OK) {
                status.setText("页稿读取失败：" + problemText(result, failure));
                updateControls();
                return;
            }
            editing = result.value();
            applyFormFields();
            if (!editing.readOnly()) rememberDraft(location);
            updateSlots();
            refreshPreview();
            status.setText(editing.readOnly() ? "指定版本只读" : dirty() ? "已恢复未正式保存的草稿" : "");
            if (editing.original() != null && !editing.readOnly()
                    && (!editing.base().equals(editing.original().info().current())
                    || editing.linkRevision() != editing.original().linkRevision())) {
                status.setText("草稿基准已变化，保留原输入，请先核对版本与引用");
            }
            updateControls();
        }));
    }

    private void applyFormFields() {
        if (editing == null) return;
        updatingFields = true;
        try {
            if (editing.original() == null) version.setText("新建页稿");
            else {
                var info = editing.original().info();
                String prefix = editing.readOnly() ? info.ref().equals(info.current())
                        ? "指定版本 · 只读" : "历史版本 · 只读" : location.step() == null ? "页稿" : "计划步骤";
                version.setText(prefix + " · V" + info.versionNumber() + "    当前正式版 V" + info.currentVersionNumber());
            }
            String name = editing.name();
            if (!nameField.getText().equals(name)) nameField.setText(name);
            if (layoutBox.getValue() != editing.layout().layout()) {
                layoutBox.setValue(editing.layout().layout());
            }
        } finally {
            updatingFields = false;
        }
    }

    private void updateSlots() {
        slotBox.getChildren().setAll(slotHeading);
        slotRows.clear();
        slotButtons.clear();
        if (editing == null) return;
        for (Slot slot : editing.layout().slots()) {
            Position position = slot.position();
            Label heading = new Label(slotName(position));
            Label chosen = new Label(slot.frame() == null ? "未选择" : shortRef(slot.frame()));
            chosen.setWrapText(true);
            if (slot.frame() != null) {
                Ref ref = slot.frame();
                var query = new Query(editing.session(), UUID.randomUUID());
                PageBatches.safe(() -> queries.detail(query, ref), "画格读取失败").thenAcceptAsync(result -> {
                    if (disposed || chosen.getParent() == null || result.status() != Status.OK) return;
                    var detail = result.value();
                    if (detail.kind() == Kind.FRAME && ref.equals(detail.info().ref())) {
                        chosen.setText(detail.name() + " · V" + detail.info().versionNumber());
                    }
                }, Platform::runLater);
            }
            chosen.setMinWidth(0);
            var row = new VBox(4, heading, chosen);
            row.setId("page-slot-" + position.name().toLowerCase(java.util.Locale.ROOT));
            slotRows.put(position, row);
            if (!editing.readOnly() && canSelect(position)) {
                Button pick = new Button(slot.frame() == null ? "选择画格…" : "重选…");
                Button clear = new Button("清除");
                pick.setId("page-pick-" + position.name().toLowerCase(java.util.Locale.ROOT));
                pick.setOnAction(event -> chooseFrame(position));
                clear.setOnAction(event -> selectFrame(position, null));
                slotButtons.add(pick);
                slotButtons.add(clear);
                row.getChildren().add(new FlowPane(4, 4, pick, clear));
            }
            slotBox.getChildren().add(row);
        }
        locateSlot();
        updateControls();
    }

    /** A location only changes the visual selection. Never rebind a draft to move focus. */
    private void locateSlot() {
        Position target = location.position();
        slotRows.forEach((position, row) -> row.setStyle(position == target
                ? "-fx-background-color: -pw-selected; -fx-border-color: -pw-accent; -fx-border-width: 0 0 0 3; -fx-padding: 4 4 4 8;"
                : ""));
        slotOutlines.forEach((position, outline) -> outline.setVisible(position == target));
        slotHeading.setText(target == null ? "画格" : slotRows.containsKey(target)
                ? "定位到" + slotName(target) : "此页没有" + slotName(target));
        if (target != null && slotRows.containsKey(target)) {
            Platform.runLater(() -> {
                if (!disposed && location.position() == target && slotRows.containsKey(target)) {
                    slots.setVvalue(target == Position.BOTTOM ? slots.getVmax() : slots.getVmin());
                }
            });
        }
    }

    private boolean canSelect(Position position) {
        if (editing.base() == null) return true;
        // Only the extra slot is editable during expansion. Retained artwork goes through Swap.
        if (editing.formalLayout().layout() == Layout.SINGLE && editing.layout().layout() == Layout.STACKED) {
            var retained = editing.formalLayout().slots().getFirst().frame();
            return editing.layout().slots().stream()
                    .anyMatch(slot -> slot.position() != position && retained.equals(slot.frame()));
        }
        return false;
    }

    private boolean editable() {
        return editing != null && !editing.readOnly() && !disposed && !loading && !discarded && !discarding && !inDialog && delivery == null;
    }

    private void updateControls() {
        boolean ready = editable();
        boolean commands = ready && !saving && !savingDraft && pending == null;
        boolean staged = !inDialog && !disposed && otherDraft != null && delivery == null;
        boolean review = delivery != null && delivery.pending() && !inDialog;
        reviewCommandButton.setVisible(review);
        reviewCommandButton.setManaged(review);
        reviewCommandButton.setDisable(!review || checkingCommand || disposed);
        if (review) reviewCommandButton.setText(delivery.displayed() ? "重试交付确认"
                : delivery.swap() ? "核对原换图" : "核对原页序");
        replace.setDisable(!(commands && editing.base() != null || staged && otherDraft.edit() instanceof Swap));
        order.setDisable(!(commands && (editing.base() != null || !dirty()) && location.step() == null
                || staged && otherDraft.edit() instanceof PageOrder));
        export.setDisable(!commands || location.step() != null);
        nameField.setDisable(!ready);
        layoutBox.setDisable(!ready);
        undoButton.setDisable(!commands || !history.canUndo());
        redoButton.setDisable(!commands || !history.canRedo());
        slotButtons.forEach(button -> button.setDisable(!ready));
        draftButton.setDisable(!commands || !dirty());
        boolean orderChanged = needsOrderReview();
        saveButton.setDisable(!commands || !dirty() || orderChanged);
        reviewOrderButton.setVisible(orderChanged);
        reviewOrderButton.setManaged(orderChanged);
        reviewOrderButton.setDisable(!commands);
        reconcileButton.setVisible(pending != null && !saving);
        reconcileButton.setManaged(pending != null && !saving);
        reconcileButton.setDisable(!ready || saving || savingDraft);
        if (changed != null) changed.run();
    }

    private void onNameChanged(String next) {
        if (updatingFields || !editable() || editing.name().equals(next)) return;
        history.remember(editing);
        editing = editing.withName(next);
        markEdited();
    }

    private void onLayoutSelected(Layout target) {
        if (updatingFields || !editable() || editing.layout().layout() == target) return;
        var before = editing;
        var attempt = editing.drafts().lastAttempt();
        var formal = saving && attempt != null ? attempt.edit().layout() : editing.formalLayout();
        boolean restore = formal != null && target == formal.layout();
        boolean empty = before.layout().slots().stream().allMatch(slot -> slot.frame() == null);
        Position position = empty || restore && target == Layout.STACKED ? Position.TOP : askKeepFrom();
        if (position == null || before != editing || !editable()) {
            revertLayoutBox();
            return;
        }
        try {
            PageLayout next = PageLayoutModel.switchLayout(before.layout(), target, position, null);
            if (restore && target == Layout.SINGLE && !formal.equals(next)) {
                status.setText("请保留原单格画格，替换原图请使用逐格换图");
                revertLayoutBox();
                return;
            }
            history.remember(before);
            editing = before.withLayout(restore ? formal : next, target == Layout.SINGLE ? position : null);
        } catch (IllegalArgumentException rejected) {
            status.setText("无法切换版式：" + rejected.getMessage());
            revertLayoutBox();
            return;
        }
        markEdited();
        updateSlots();
        refreshPreview();
    }

    private void revertLayoutBox() {
        if (editing == null) return;
        updatingFields = true;
        try {
            layoutBox.setValue(editing.layout().layout());
        } finally {
            updatingFields = false;
        }
    }

    private Position askKeepFrom() {
        ChoiceDialog<String> dialog = new ChoiceDialog<>("上格", List.of("上格", "下格"));
        dialog.initOwner(root.getScene().getWindow());
        dialog.setTitle("切换版式");
        dialog.setHeaderText(editing.layout().layout() == Layout.SINGLE
                ? "将原画格放在哪一格？" : "缩为单格后，只保留选中的画格。确认保留哪一格？");
        return dialog.showAndWait().map(v -> "上格".equals(v) ? Position.TOP : Position.BOTTOM).orElse(null);
    }

    private void chooseFrame(Position position) {
        if (!editable() || !canSelect(position)) return;
        var layout = editing.layout();
        new FramePicker(root, editing.session(), queries).show().ifPresent(ref -> {
            if (editable() && editing.layout().equals(layout) && canSelect(position)) {
                selectFrame(position, ref);
            } else status.setText("页面已更新，请重新选择格位");
        });
    }

    private void selectFrame(Position position, Ref frame) {
        if (!editable() || !canSelect(position)) return;
        boolean positionExists = editing.layout().slots().stream()
                .anyMatch(slot -> slot.position() == position);
        if (!positionExists) return;
        PageLayout nextLayout = PageLayoutModel.selectFrame(editing.layout(), position, frame);
        if (nextLayout.equals(editing.layout())) return;
        history.remember(editing);
        editing = editing.withLayout(nextLayout, null);
        markEdited();
        updateSlots();
        refreshPreview();
    }

    private void markEdited() {
        if (editing == null) return;
        try {
            editing.drafts().beginEdit();
        } catch (IllegalStateException ignored) {
            return;
        }
        scheduleAutosave();
        status.setText(pending == null || saving ? "有未保存的正式修改" : "请先核对原保存，再暂存新修改");
        updateControls();
    }

    private void scheduleAutosave() {
        pause.playFromStart();
        if (continuous.getStatus() != Animation.Status.RUNNING) continuous.playFromStart();
    }

    private void stopAutosave() {
        continuous.stop();
        pause.stop();
    }

    private void autoStore() {
        if (editable() && editing.drafts().localSequence() > editing.drafts().savedSequence()) storeDraft();
    }

    private void refreshPreview() {
        if (editing == null || disposed) return;
        pagePane.getChildren().clear();
        long token = ++previewGeneration;
        long generation = loadGeneration;
        PageLayout layout = editing.layout();
        previewStatus.setText("预览更新中…");
        CompletionStage<Result<PagePreviewLoader.LoadedPage>> loaded;
        try {
            loaded = previewLoader.load(editing.session(), layout, PROFILE);
            if (loaded == null) {
                loaded = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "预览读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            loaded = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "预览读取失败"));
        }
        loaded.whenComplete((result, failure) -> {
            if (token != previewGeneration || generation != loadGeneration) return;
            if (failure != null || result == null || result.status() != Status.OK) {
                String message = problemText(result, failure);
                onFx(() -> {
                    if (token == previewGeneration) {
                        previewStatus.setText("预览失败：" + message);
                    }
                });
                return;
            }
            PagePreviewLoader.LoadedPage page = result.value();
            CompletableFuture.supplyAsync(() -> decodeImages(page.images()))
                    .whenComplete((images, decodeFailure) -> onFx(() -> {
                        if (token != previewGeneration || generation != loadGeneration
                                || disposed) return;
                        if (decodeFailure != null || images == null) {
                            previewStatus.setText("预览图像解码失败");
                            return;
                        }
                        renderPreview(page, images);
                    }));
        });
    }

    private static Map<Position, Image> decodeImages(
            Map<Position, PagePreviewLoader.LoadedImage> images) {
        Map<Position, Image> decoded = new EnumMap<>(Position.class);
        for (Map.Entry<Position, PagePreviewLoader.LoadedImage> entry : images.entrySet()) {
            PagePreviewLoader.LoadedImage loaded = entry.getValue();
            Image image = new Image(new ByteArrayInputStream(loaded.bytes()));
            if (!image.isError() && image.getWidth() > 0 && image.getHeight() > 0) {
                decoded.put(entry.getKey(), image);
            }
        }
        return decoded;
    }

    private void renderPreview(PagePreviewLoader.LoadedPage page, Map<Position, Image> images) {
        pagePane.getChildren().clear();
        slotOutlines.clear();
        pagePane.setPrefSize(PROFILE.width() * PREVIEW_SCALE,
                PROFILE.height() * PREVIEW_SCALE);
        Rectangle background = new Rectangle(PROFILE.width() * PREVIEW_SCALE,
                PROFILE.height() * PREVIEW_SCALE, Color.web(PROFILE.background()));
        background.setStroke(Color.web("#c6ccd6"));
        pagePane.getChildren().add(background);
        for (PagePreviewGeometry.SlotPreview preview : page.geometry().slots()) {
            PagePreviewGeometry.Box box = preview.box();
            Image image = images.get(preview.position());
            PagePreviewGeometry.Box draw = preview.image();
            if (image != null && draw != null) {
                ImageView view = new ImageView(image);
                view.setFitWidth(draw.width() * PREVIEW_SCALE);
                view.setFitHeight(draw.height() * PREVIEW_SCALE);
                view.setPreserveRatio(false);
                view.setLayoutX(draw.x() * PREVIEW_SCALE);
                view.setLayoutY(draw.y() * PREVIEW_SCALE);
                pagePane.getChildren().add(view);
            } else {
                Rectangle placeholder = new Rectangle(box.width() * PREVIEW_SCALE,
                        box.height() * PREVIEW_SCALE);
                placeholder.setX(box.x() * PREVIEW_SCALE);
                placeholder.setY(box.y() * PREVIEW_SCALE);
                placeholder.setFill(Color.TRANSPARENT);
                placeholder.setStroke(Color.web("#94a3b8"));
                placeholder.getStrokeDashArray().addAll(6.0, 6.0);
                Label label = new Label("未选择画格");
                label.setLayoutX((box.x() + 12) * PREVIEW_SCALE);
                label.setLayoutY((box.y() + 12) * PREVIEW_SCALE);
                label.setStyle("-fx-text-fill: #64748b;");
                pagePane.getChildren().addAll(placeholder, label);
            }
            var outline = new Rectangle(box.x() * PREVIEW_SCALE, box.y() * PREVIEW_SCALE,
                    box.width() * PREVIEW_SCALE, box.height() * PREVIEW_SCALE);
            outline.setStyle("-fx-fill: transparent; -fx-stroke: -pw-accent; -fx-stroke-width: 5;");
            outline.setMouseTransparent(true);
            outline.setVisible(location.position() == preview.position());
            outline.setId("page-outline-" + preview.position().name().toLowerCase(java.util.Locale.ROOT));
            slotOutlines.put(preview.position(), outline);
            pagePane.getChildren().add(outline);
        }
        double bandTop = (PROFILE.height() - PROFILE.margin()
                - PROFILE.pageNumberBand()) * PREVIEW_SCALE;
        Label pageNumber = new Label("页码区域");
        pageNumber.setStyle("-fx-text-fill: #94a3b8; -fx-font-size: 11px;");
        pageNumber.setPrefWidth(PROFILE.contentWidth() * PREVIEW_SCALE);
        pageNumber.setAlignment(Pos.CENTER);
        pageNumber.setLayoutX(PROFILE.margin() * PREVIEW_SCALE);
        pageNumber.setLayoutY(bandTop);
        pagePane.getChildren().add(pageNumber);
        previewStatus.setText(page.layout().layout() == Layout.SINGLE
                ? "单格等比预览" : "上下双格等比预览");
    }

    /** The desktop can offer the same save/keep/discard choices as an asset editor.
     * A mark is valid only while the page has no command, dialog or in-flight save. */
    public DraftMark leaveMark() {
        if (!editable() || !dirty() || pending != null || savingDraft || saving) return null;
        return new DraftMark(editing.drafts().draftId(), editing.drafts().localSequence());
    }

    public boolean staged() {
        var mark = leaveMark();
        var head = mark == null ? null : editing.drafts().latestHead();
        return head != null && mark.draft().equals(head.id()) && mark.sequence() == head.sequence();
    }

    public CompletionStage<Boolean> keepDraft(DraftMark mark) {
        if (!mark.equals(leaveMark())) return CompletableFuture.completedFuture(false);
        return staged() ? CompletableFuture.completedFuture(true) : storeDraft();
    }

    public void confirmDiscard(DraftMark mark) {
        if (mark.equals(leaveMark())) confirmedDiscard = mark.sequence();
    }

    private CompletionStage<Boolean> storeDraft() {
        if (!editable() || pending != null || savingDraft || saving) return CompletableFuture.completedFuture(false);
        stopAutosave();
        if (!editing.drafts().dirty()) {
            status.setText("没有需要暂存的修改");
            return CompletableFuture.completedFuture(false);
        }
        long generation = loadGeneration;
        PageEditing snapshot = editing;
        DraftMark mark = snapshot.drafts().submitMark();
        PageEdit edit;
        try {
            edit = service.pageEdit(snapshot);
        } catch (RuntimeException invalid) {
            status.setText("不能暂存：页面基准不完整");
            return CompletableFuture.completedFuture(false);
        }
        savingDraft = true;
        updateControls();
        status.setText("正在暂存草稿…");
        CompletionStage<Result<DraftHead>> stored;
        try {
            stored = snapshot.drafts().store(snapshot.session(), mark, edit);
            if (stored == null) {
                stored = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "草稿暂存没有返回结果"));
            }
        } catch (RuntimeException failure) {
            stored = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "草稿暂存失败"));
        }
        return stored.handleAsync((result, failure) -> {
            if (generation != loadGeneration || disposed) return false;
            savingDraft = false;
            if (editing.drafts().localSequence() > mark.sequence()) scheduleAutosave();
            if (failure != null || result == null || result.status() != Status.OK) {
                status.setText("草稿暂存未成功：" + problemText(result, failure));
            } else {
                status.setText(!editing.preservesArtwork() ? "草稿已暂存。已有画格需通过逐格换图确认"
                        : editing.drafts().localSequence() > mark.sequence() ? "后续输入待暂存" : "已暂存，尚未正式保存");
            }
            updateControls();
            return failure == null && result != null && result.status() == Status.OK && staged();
        }, Platform::runLater);
    }

    private boolean needsOrderReview() {
        return editing != null && editing.drafts().orderConflict(editing) != null;
    }

    private boolean sameNewPage(long generation, PageEditing before) {
        return generation == loadGeneration && editable() && editing.base() == null
                && editing.drafts() == before.drafts() && before.drafts().draftId().equals(location.draft())
                && before.session().equals(editing.session()) && before.session().equals(location.session());
    }

    private void reviewOrder() {
        if (!editable() || saving || savingDraft || pending != null || !needsOrderReview()) return;
        long generation = loadGeneration;
        PageEditing before = editing;
        boolean unstaged = before.drafts().localSequence() > before.drafts().savedSequence();
        // Allow input throughout the review, but serialize all draft writes.
        stopAutosave();
        savingDraft = true;
        updateControls();
        status.setText("正在读取正式页序…");
        service.reviewOrder(before).thenComposeAsync(reply -> {
            if (reply.status() != Status.OK) return completed(PageResults.<PageEditing>copyFailure(reply));
            if (!sameNewPage(generation, before)) {
                return completed(PageResults.<PageEditing>failed(Code.STATE_CONFLICT, "页稿已切换"));
            }
            var review = reply.value();
            int count = review.order().members().size();
            String prompt = "正式页序已发生变化。当前正式页面共 " + count + " 页，保存时新页将追加到第 "
                    + (count + 1) + " 页。是否按此页序暂存当前页稿？确认后仍需手动保存。";
            return PageBatches.safe(() -> workbench.confirm("重新核对页序", prompt), "无法确认页序")
                    .thenComposeAsync(answer -> {
                        if (answer.status() != Status.OK) return completed(PageResults.<PageEditing>copyFailure(answer));
                        if (!answer.value() || !sameNewPage(generation, before)) {
                            return completed(PageResults.<PageEditing>failed(Code.CANCELLED, "已取消核对，已保留当前修改"));
                        }
                        status.setText("正在按新页序暂存页稿…");
                        return service.confirmOrder(editing, review);
                    }, Platform::runLater);
        }, Platform::runLater).whenCompleteAsync((reply, failure) -> {
            if (!sameNewPage(generation, before)) return;
            savingDraft = false;
            if (failure != null || reply == null || reply.status() != Status.OK) {
                status.setText("页序尚未更新。" + problemText(reply, failure));
                if (unstaged || before != editing) scheduleAutosave();
            } else {
                // Input while put was pending already has a newer sequence. Keep its content.
                editing = editing.withOrderRevision(reply.value().orderRevision());
                status.setText("页序已核对。请点击“保存页稿”正式保存。");
                autoStore();
            }
            updateControls();
        }, Platform::runLater);
    }

    @Override
    public CompletionStage<Result<Unit>> execute(TabAction action) {
        if (!editable()) return completed(PageResults.failed(Code.FORBIDDEN, "当前页稿不可编辑"));
        if (action == TabAction.UNDO) return historyAction(true);
        if (action == TabAction.REDO) return historyAction(false);
        if (action != TabAction.SAVE) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT, "页稿页签暂不支持该操作"));
        }
        if (editing == null || disposed) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "页稿尚未就绪"));
        }
        if (loading) {
            return completed(PageResults.failed(Code.RESOURCE_BUSY, "页稿仍在读取"));
        }
        if (saving || savingDraft) {
            return completed(PageResults.failed(Code.RESOURCE_BUSY, "页稿正在保存"));
        }
        if (pending != null) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "上次保存结果尚未确认，请先核对原操作号"));
        }
        if (needsOrderReview()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "正式页序已变化，请先重新核对页序"));
        }
        if (!dirty()) {
            return completed(PageResults.ok(Unit.DONE));
        }
        return saveFormally();
    }

    private CompletionStage<Result<Unit>> historyAction(boolean undo) {
        if (editing == null || disposed || discarded || editing.drafts().discarded()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "页稿尚未就绪"));
        }
        if (loading) {
            return completed(PageResults.failed(Code.RESOURCE_BUSY, "页稿仍在读取"));
        }
        if (saving || savingDraft) {
            return completed(PageResults.failed(Code.RESOURCE_BUSY, "页稿正在保存"));
        }
        if (pending != null) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "上次保存结果尚未确认，请先核对原操作号"));
        }
        Optional<PageEditing> restored = undo ? history.undo(editing) : history.redo(editing);
        if (restored.isEmpty()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    undo ? "没有可撤销的修改" : "没有可重做的修改"));
        }
        PageEditing next = restored.get();
        try {
            next.drafts().beginEdit();
        } catch (IllegalStateException closed) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "草稿已放弃"));
        }
        editing = next;
        applyFormFields();
        updateSlots();
        refreshPreview();
        scheduleAutosave();
        status.setText(undo ? "已撤销，未保存的正式修改" : "已重做，未保存的正式修改");
        updateControls();
        return completed(PageResults.ok(Unit.DONE));
    }

    private CompletionStage<Result<Unit>> saveFormally() {
        CompletableFuture<Result<Unit>> answer = new CompletableFuture<>();
        var attempt = service.freeze(editing, new OperationId(UUID.randomUUID()), location.step());
        beginSave(attempt, false, answer);
        return answer;
    }

    private void reconcilePending() {
        if (!editable() || pending == null || saving || savingDraft) return;
        beginSave(pending, true, new CompletableFuture<>());
    }

    private void beginSave(PageSubmission attempt, boolean reconcile, CompletableFuture<Result<Unit>> answer) {
        long generation = loadGeneration;
        stopAutosave();
        pending = attempt;
        saving = true;
        updateControls();
        status.setText(reconcile ? "正在核对原保存…" : "正在保存页稿…");
        var result = reconcile ? service.reconcileSaved(attempt) : service.save(attempt);
        result.whenCompleteAsync((reply, failure) -> {
            if (disposed || generation != loadGeneration) {
                answer.complete(PageResults.failed(Code.STATE_CONFLICT, "页稿已切换"));
                return;
            }
            if (failure != null || reply == null || reply.status() == Status.UNKNOWN) {
                unresolved(answer, attempt, "保存结果未确认，请核对原保存");
                return;
            }
            if (reply.status() != Status.OK) {
                status.setText(needsOrderReview() ? "正式页序已变化，页稿尚未保存。可继续编辑，保存前请重新核对页序。"
                        : "未保存。" + problemText(reply, null));
                confirmSave(attempt, reply, answer);
                return;
            }
            var submitted = reply.value();
            service.rebaseAfterSave(editing, submitted).whenCompleteAsync((bound, error) -> {
                if (disposed || generation != loadGeneration) {
                    answer.complete(PageResults.failed(Code.STATE_CONFLICT, "页稿已切换"));
                    return;
                }
                if (error != null || bound == null || bound.status() != Status.OK) {
                    unresolved(answer, attempt, "已保存，新版本尚未绑定。请核对原保存。" + problemText(bound, error));
                    return;
                }
                // The detail query itself may also have been in flight during a user edit.
                var latest = editing;
                editing = latest.drafts().localSequence() > submitted.submitted().sequence()
                        ? bound.value().withContentFrom(latest) : bound.value();
                history.clear();
                applyFormFields();
                rememberSavedLocation();
                updateSlots();
                refreshPreview();
                status.setText(dirty() ? "页稿已保存，后续修改尚未正式保存" : "页稿已保存");
                confirmSave(attempt, reply, answer);
            }, Platform::runLater);
        }, Platform::runLater);
    }

    /** The inbox must not acknowledge a page that is still reconciling its submitted snapshot. */
    public boolean ownsPending(PendingOperation operation) {
        return !disposed && pending != null && pending.key().equals(operation.key());
    }

    private void confirmSave(PageSubmission attempt, Result<PageSaveOutcome> displayed,
                             CompletableFuture<Result<Unit>> answer) {
        CompletionStage<Boolean> confirmed;
        try {
            confirmed = tools == null || tools.projects() == null ? CompletableFuture.completedFuture(true)
                    : ReceiptDelivery.confirmDisplayed(tools.projects(), tools.commands(),
                            Optional.of(attempt.write().session()), attempt.key(), displayed);
        } catch (RuntimeException error) {
            confirmed = CompletableFuture.completedFuture(false);
        }
        confirmed.whenCompleteAsync((done, error) -> {
            if (disposed || pending != attempt) {
                answer.complete(PageResults.failed(Code.STATE_CONFLICT, "页稿已切换"));
                return;
            }
            saving = false;
            pending = null;
            if (error != null || !Boolean.TRUE.equals(done)) {
                status.setText(status.getText() + "。交付确认未完成，请在「核对操作」中核实原结果。");
            }
            updateControls();
            if (displayed.status() == Status.OK) autoStore();
            else if (editing.drafts().localSequence() > editing.drafts().savedSequence()) scheduleAutosave();
            answer.complete(displayed.status() == Status.OK ? PageResults.ok(Unit.DONE) : PageResults.copyFailure(displayed));
        }, Platform::runLater);
    }

    private void unresolved(CompletableFuture<Result<Unit>> answer, PageSubmission attempt, String message) {
        saving = false;
        pending = attempt;
        status.setText(message);
        updateControls();
        answer.complete(PageResults.unknown(message));
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        if (disposed) return completed(PageResults.ok(Leave.CLEAN));
        if (inDialog || discarding) return completed(PageResults.unknown("请先完成当前操作"));
        if (loading) return completed(PageResults.<Leave>unknown("页稿仍在读取"));
        if (saving || savingDraft) return completed(PageResults.<Leave>unknown("页稿正在保存"));
        if (pending != null) {
            return completed(PageResults.<Leave>unknown("上次保存结果尚未确认，请先核对原操作号"));
        }
        if (delivery != null) {
            var receiver = delivery;
            if (!receiver.pending() || dirty() || checkingCommand && receiver.terminal() != null) {
                return completed(PageResults.unknown("请先在页签核对原换图或页序操作"));
            }
            // A clean tab may close only if the exact key and draft are recoverable from Core.
            return receiver.recorded().thenApplyAsync(durable -> durable && owns(receiver)
                    && (!checkingCommand || receiver.terminal() == null) && !dirty() ? PageResults.ok(Leave.CLEAN)
                    : PageResults.unknown("未核实持久记录，请先在本页签核对原提交"), Platform::runLater);
        }
        if (!dirty()) return completed(PageResults.ok(Leave.CLEAN));
        long sequence = editing.drafts().localSequence();
        CompletionStage<Result<Boolean>> asking;
        try {
            asking = workbench.confirm("离开页稿", "页稿有未保存的正式修改，是否先保存？");
            if (asking == null) {
                return completed(PageResults.<Leave>unknown("无法确认离开方式"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.<Leave>unknown("无法确认离开方式"));
        }
        return asking.handle((answer, failure) -> answer).thenCompose(answer -> {
            if (answer == null || answer.status() != Status.OK) {
                return completed(PageResults.<Leave>unknown("无法确认离开方式"));
            }
            if (Boolean.TRUE.equals(answer.value())) {
                return completed(PageResults.ok(Leave.SAVE));
            }
            CompletionStage<Result<Boolean>> discarding;
            try {
                discarding = workbench.confirm("放弃页稿修改", "确定放弃未保存的修改吗？");
                if (discarding == null) {
                    return completed(PageResults.<Leave>unknown("无法确认放弃方式"));
                }
            } catch (RuntimeException failure) {
                return completed(PageResults.<Leave>unknown("无法确认放弃方式"));
            }
            return discarding.handle((confirmed, failure) -> confirmed).thenApply(confirmed -> {
                if (confirmed == null || confirmed.status() != Status.OK) {
                    return PageResults.<Leave>unknown("无法确认放弃方式");
                }
                if (Boolean.TRUE.equals(confirmed.value()) && sequence == editing.drafts().localSequence()) {
                    confirmedDiscard = sequence;
                    return PageResults.ok(Leave.DISCARD);
                }
                return PageResults.ok(Leave.CANCEL);
            });
        });
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (discarded) return completed(PageResults.ok(Unit.DONE));
        if (!editable() || saving || savingDraft || pending != null
                || confirmedDiscard != editing.drafts().localSequence()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "请先确认放弃本次修改"));
        }
        stopAutosave();
        discarding = true;
        updateControls();
        return editing.drafts().discard(editing.session()).thenApplyAsync(result -> {
            discarding = false;
            if (!disposed && result.status() == Status.OK) {
                discarded = true;
                history.clear();
                status.setText("草稿已放弃");
            }
            updateControls();
            return result;
        }, Platform::runLater);
    }

    /** Let the owning workbench refresh title, dirty indicator and commands after async changes. */
    public void onChanged(Runnable listener) {
        if (!disposed) changed = java.util.Objects.requireNonNull(listener);
    }

    public String displayTitle() {
        if (editing == null) return otherDraft == null ? "页面" : version.getText();
        var name = editing.name().isBlank() ? "新建页稿" : editing.name();
        return editing.readOnly() ? name + " · V" + editing.original().info().versionNumber() + "（只读）" : name;
    }

    /** Only a live page form may answer an asset link. Swap/order drafts have their own scope. */
    public boolean acceptsLiveLink(AssetId asset) {
        return !disposed && !discarded && !discarding && location.plan() == null && location.exact() == null && otherDraft == null
                && (location.draft() == null || editing != null)
                && (asset == null ? openedNew && location.asset() == null : asset.equals(location.asset()));
    }

    public boolean discarded() { return discarded; }

    @Override
    public Location location() {
        return location;
    }

    @Override
    public Node content() {
        return root;
    }

    @Override
    public void activate(Location target) {
        if (disposed || discarded || discarding) return;
        if (target.position() != null) {
            location = new Location(location.view(), location.session(), location.asset(), location.exact(),
                    location.compareWith(), location.draft(), target.position(), location.linkPosition(),
                    location.task(), location.candidate(), location.plan(), location.step());
            if (editing != null) locateSlot();
        }
        if (loading || delivery != null) return;
        if (otherDraft != null) {
            if (target.draft() == null && !inDialog) load(target);
            return;
        }
        if (editing == null || editing.readOnly() && !java.util.Objects.equals(location.exact(), target.exact())) load(target);
        else refreshCurrentVersion();
    }

    /** Re-read the pointer on activation or an external version change. Do not replay a draft
     * or replace a form if the user has edited it or entered a command in the meantime. */
    public void refreshCurrentVersion() {
        PageEditing shown = editing;
        if (!canRefreshPointer()) return;
        long ticket = ++currentRead;
        var q = new Query(shown.session(), UUID.randomUUID());
        PageBatches.safe(() -> queries.summary(q, shown.base().asset()), "当前版读取失败")
                .thenAcceptAsync(result -> {
                    if (ticket != currentRead || editing != shown || !canRefreshPointer()) return;
                    if (result.status() != Status.OK || !shown.base().asset().equals(result.value().id())) return;
                    var summary = result.value();
                    if (shown.readOnly()) {
                        if (!shown.original().info().current().equals(summary.current())) load(location);
                    } else if (dirty() || location.exact() != null) {
                        version.setText("页稿 · V" + shown.original().info().versionNumber()
                                + "    当前正式版 V" + summary.currentVersionNumber());
                        if (!shown.base().equals(summary.current())) status.setText(CHANGED_PAGE);
                        else if (CHANGED_PAGE.equals(status.getText())) status.setText("页稿基准已是当前版本");
                    } else if (!shown.base().equals(summary.current())) {
                        load(new Location(View.PAGE, shown.session(), summary.id(), null, null,
                                null, null, null, null, null, null, null));
                    }
                }, Platform::runLater);
    }

    private boolean canRefreshPointer() {
        return editing != null && editing.original() != null && !disposed && !loading && !discarded
                && !discarding && !inDialog && !saving && !savingDraft && pending == null
                && delivery == null && location.plan() == null;
    }

    @Override
    public void deactivate() {
        // Drafts remain B's responsibility; the tab stays alive and keeps its sequence.
        ++currentRead;
    }

    @Override
    public boolean dirty() {
        return !disposed && !discarded && editing != null && editing.drafts().dirty();
    }

    @Override
    public Set<TabAction> enabled() {
        if (!editable() || saving || savingDraft || pending != null) return Set.of();
        var actions = EnumSet.noneOf(TabAction.class);
        if (dirty() && !needsOrderReview()) actions.add(TabAction.SAVE);
        if (history.canUndo()) actions.add(TabAction.UNDO);
        if (history.canRedo()) actions.add(TabAction.REDO);
        return actions;
    }

    @Override
    public void close() {
        stopAutosave();
        changed = null;
        if (delivery != null) delivery.detach();
        disposed = true;
        loadGeneration++;
        previewGeneration++;
        updateControls();
    }

    private void rememberDraft(Location current) {
        if (editing == null) return;
        location = new Location(current.view(), current.session(),
                editing.base() == null ? current.asset() : editing.base().asset(),
                editing.original() != null && !editing.base().equals(editing.original().info().current())
                        ? editing.base() : current.step() == null ? null : current.exact(),
                current.compareWith(), editing.drafts().draftId(), current.position(),
                current.linkPosition(), current.task(), current.candidate(), current.plan(),
                current.step());
    }

    private void rememberSavedLocation() {
        if (editing == null || editing.base() == null) return;
        location = new Location(View.PAGE, location.session(), editing.base().asset(),
                null, null, editing.drafts().draftId(), null,
                location.linkPosition(), location.task(), location.candidate(), location.plan(),
                location.step());
    }

    private static String slotName(Position position) {
        return switch (position) {
            case FULL -> "整页";
            case TOP -> "上格";
            case BOTTOM -> "下格";
        };
    }

    private static String shortRef(Ref ref) {
        return "画格 " + ref.asset().value().toString().substring(0, 8)
                + " · " + ref.version().value().toString().substring(0, 8);
    }

    private static String problemText(Result<?> result, Throwable failure) {
        if (failure != null) {
            return failure.getClass().getSimpleName();
        }
        if (result == null) return "没有返回结果";
        if (result.problem() == null) return result.status().name();
        String message = result.problem().message();
        return message == null || message.isBlank()
                ? result.problem().code().name() : message;
    }

    private static void onFx(Runnable action) {
        if (Platform.isFxApplicationThread()) action.run();
        else Platform.runLater(action);
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }

}
