package org.panelweft.generation.page;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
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
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;

import org.panelweft.api.Access;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Filter;
import org.panelweft.api.Kind;
import org.panelweft.api.Layout;
import org.panelweft.api.OperationId;
import org.panelweft.api.PageEdit;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Slot;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.Unit;
import org.panelweft.api.Window;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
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

    private final PageEditService service;
    private final AssetQueryService queries;
    private final PagePreviewLoader previewLoader;
    private final Workbench workbench;
    private final BorderPane root = new BorderPane();
    private final TextField nameField = new TextField();
    private final ComboBox<Layout> layoutBox = new ComboBox<>();
    private final VBox slotBox = new VBox(8);
    private final VBox statusBox = new VBox(4);
    private final Label status = new Label();
    private final Label previewStatus = new Label();
    private final StackPane pagePane = new StackPane();
    private final Button draftButton = new Button("暂存草稿");
    private final Button saveButton = new Button("保存页稿");
    private final Button reconcileButton = new Button("核对原保存");
    private final Button undoButton = new Button("撤销");
    private final Button redoButton = new Button("重做");
    private final List<Button> slotButtons = new ArrayList<>();
    private final PageEditHistory history = new PageEditHistory();

    private Location location;
    private PageEditing editing;
    private long loadGeneration;
    private long previewGeneration;
    private boolean loading;
    private boolean savingDraft;
    private boolean saving;
    private boolean updatingFields;
    private boolean disposed;
    private boolean discarded;
    private OperationId pendingOperation;
    private DraftMark pendingSubmitted;

    PageTab(Location target, PageEditService service, AssetQueryService queries,
            ResourceService resources, Workbench workbench) {
        this.location = target;
        this.service = service;
        this.queries = queries;
        this.previewLoader = new PagePreviewLoader(queries, resources);
        this.workbench = workbench;
        build();
        load(target);
    }

    private void build() {
        nameField.setPromptText("页面名称");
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
        undoButton.setOnAction(event -> execute(TabAction.UNDO));
        redoButton.setOnAction(event -> execute(TabAction.REDO));
        draftButton.getStyleClass().add("primary");
        HBox bar = new HBox(8, new Label("页名"), nameField, new Label("版式"), layoutBox,
                undoButton, redoButton, draftButton, saveButton, reconcileButton);
        bar.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(nameField, Priority.ALWAYS);

        slotBox.setPrefWidth(230);
        slotBox.setMinWidth(210);
        slotBox.setPadding(new Insets(0, 0, 0, 12));

        pagePane.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        pagePane.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        pagePane.setStyle("-fx-background-color: " + PROFILE.background()
                + "; -fx-border-color: #c6ccd6;");
        ScrollPane scroll = new ScrollPane(pagePane);
        scroll.setFitToWidth(true);
        scroll.setPannable(true);
        StackPane center = new StackPane(scroll);
        center.setPadding(new Insets(10));

        status.setWrapText(true);
        previewStatus.setWrapText(true);
        previewStatus.setStyle("-fx-text-fill: #64748b;");
        statusBox.getChildren().addAll(status, previewStatus);

        root.setTop(new VBox(8, new Label("页稿"), bar));
        root.setCenter(center);
        root.setRight(slotBox);
        root.setBottom(statusBox);
        root.setPadding(new Insets(12));
        updateControls();
    }

    private void load(Location target) {
        long generation = ++loadGeneration;
        long preview = ++previewGeneration;
        loading = true;
        editing = null;
        history.clear();
        pendingOperation = null;
        pendingSubmitted = null;
        discarded = false;
        status.setText("正在读取页稿…");
        previewStatus.setText("");
        pagePane.getChildren().clear();
        slotButtons.clear();
        updateControls();
        CompletionStage<Result<PageEditing>> opened;
        try {
            opened = service.open(target);
            if (opened == null) {
                opened = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页稿读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            opened = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "页稿读取失败"));
        }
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
            rememberDraft(location);
            updateSlots();
            refreshPreview();
            status.setText(editing.drafts().localSequence() > 0
                    ? "已恢复草稿（序号 " + editing.drafts().localSequence() + "）"
                    : "页稿已打开");
            updateControls();
        }));
    }

    private void applyFormFields() {
        if (editing == null) return;
        updatingFields = true;
        try {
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
        slotBox.getChildren().setAll(new Label("画格"));
        slotButtons.clear();
        if (editing == null) return;
        for (Slot slot : editing.layout().slots()) {
            Position position = slot.position();
            Label heading = new Label(slotName(position));
            Label chosen = new Label(slot.frame() == null ? "未选择" : shortRef(slot.frame()));
            chosen.setWrapText(true);
            Button pick = new Button(slot.frame() == null ? "选择正式画格…" : "更换画格…");
            Button clear = new Button("清除");
            pick.setOnAction(event -> chooseFrame(position));
            clear.setOnAction(event -> selectFrame(position, null));
            slotButtons.add(pick);
            slotButtons.add(clear);
            VBox row = new VBox(4, heading, chosen, new HBox(6, pick, clear));
            slotBox.getChildren().add(row);
        }
        updateControls();
    }

    private void updateControls() {
        boolean ready = editing != null && !loading && !disposed && !discarded;
        nameField.setDisable(!ready);
        layoutBox.setDisable(!ready);
        undoButton.setDisable(!ready || saving || savingDraft || pendingOperation != null
                || !history.canUndo());
        redoButton.setDisable(!ready || saving || savingDraft || pendingOperation != null
                || !history.canRedo());
        for (Button button : slotButtons) {
            button.setDisable(!ready);
        }
        draftButton.setDisable(!ready || !dirty() || savingDraft || saving);
        saveButton.setDisable(!ready || !dirty() || saving || savingDraft
                || pendingOperation != null);
        reconcileButton.setDisable(!ready || pendingOperation == null
                || saving || savingDraft);
    }

    private void onNameChanged(String next) {
        if (updatingFields || editing == null || editing.name().equals(next)) return;
        history.remember(editing);
        editing = editing.withName(next);
        markEdited();
    }

    private void onLayoutSelected(Layout target) {
        if (updatingFields || editing == null || loading || disposed) return;
        if (editing.layout().layout() == target) return;
        if (target == Layout.SINGLE && editing.layout().layout() == Layout.STACKED
                && editing.layout().slots().stream().anyMatch(slot -> slot.frame() != null)) {
            status.setText("暂禁有图缩格：请先清除上下画格再改回单格");
            revertLayoutBox();
            return;
        }
        Position keep = askKeepFrom();
        if (keep == null) {
            revertLayoutBox();
            return;
        }
        try {
            PageLayout nextLayout = PageLayoutModel.switchLayout(editing.layout(), target,
                    keep, null);
            history.remember(editing);
            editing = editing.withLayout(nextLayout, keep);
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
        ChoiceDialog<Position> dialog = new ChoiceDialog<>(Position.TOP,
                List.of(Position.TOP, Position.BOTTOM));
        dialog.setTitle("切换版式");
        dialog.setHeaderText(editing.layout().layout() == Layout.SINGLE
                ? "原单格画格放到哪个位置？" : "空双格缩回单格时保留哪个位置？");
        dialog.setContentText("保留位置：");
        return dialog.showAndWait().orElse(null);
    }

    private void chooseFrame(Position position) {
        if (editing == null || loading || disposed) return;
        Session session = editing.session();
        long generation = loadGeneration;
        CompletionStage<Result<Batch<Summary>>> searched;
        try {
            searched = queries.search(new Window(new Query(session, UUID.randomUUID()),
                    0, 100, null), new Filter(Kind.FRAME, null, Purpose.LAYOUT, false));
            if (searched == null) {
                searched = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "画格查询没有返回结果"));
            }
        } catch (RuntimeException failure) {
            searched = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "画格查询失败"));
        }
        searched.whenComplete((result, failure) -> onFx(() -> {
            if (generation != loadGeneration || disposed || editing == null) return;
            if (failure != null || result == null || result.status() != Status.OK) {
                status.setText("画格查询失败：" + problemText(result, failure));
                return;
            }
            List<FrameChoice> choices = result.value().items().stream()
                    .filter(summary -> summary.content() == Access.AVAILABLE
                            && summary.ability().selectable())
                    .map(FrameChoice::new)
                    .toList();
            if (choices.isEmpty()) {
                status.setText("没有可选的已保存画格");
                return;
            }
            ChoiceDialog<FrameChoice> dialog = new ChoiceDialog<>(choices.getFirst(), choices);
            dialog.setTitle("选择正式画格");
            dialog.setHeaderText("选择已保存的正式画格（当前版）");
            dialog.setContentText("画格：");
            dialog.showAndWait().ifPresent(choice -> selectFrame(position,
                    choice.summary().current()));
        }));
    }

    private void selectFrame(Position position, Ref frame) {
        if (editing == null || loading || disposed) return;
        boolean positionExists = editing.layout().slots().stream()
                .anyMatch(slot -> slot.position() == position);
        if (!positionExists) return;
        PageLayout nextLayout = PageLayoutModel.selectFrame(editing.layout(), position, frame);
        if (nextLayout.equals(editing.layout())) return;
        history.remember(editing);
        editing = editing.withLayout(nextLayout, editing.keepFrom());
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
        status.setText("有未保存的正式修改");
        updateControls();
    }

    private void refreshPreview() {
        if (editing == null || disposed) return;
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

    private void storeDraft() {
        if (editing == null || loading || disposed || discarded || savingDraft || saving) return;
        if (!editing.drafts().dirty()) {
            status.setText("没有需要暂存的修改");
            return;
        }
        long generation = loadGeneration;
        PageEditing snapshot = editing;
        DraftMark mark = snapshot.drafts().submitMark();
        PageEdit edit;
        try {
            edit = service.pageEdit(snapshot);
        } catch (RuntimeException invalid) {
            status.setText("不能暂存：页面基准不完整");
            return;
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
        stored.whenComplete((result, failure) -> onFx(() -> {
            if (generation != loadGeneration || disposed) return;
            savingDraft = false;
            if (failure != null || result == null || result.status() != Status.OK) {
                status.setText("草稿暂存未成功：" + problemText(result, failure));
            } else {
                status.setText("草稿已暂存（序号 " + result.value().sequence() + "）");
            }
            updateControls();
        }));
    }

    @Override
    public CompletionStage<Result<Unit>> execute(TabAction action) {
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
        if (pendingOperation != null) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "上次保存结果尚未确认，请先核对原操作号"));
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
        if (pendingOperation != null) {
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
        status.setText(undo ? "已撤销，未保存的正式修改" : "已重做，未保存的正式修改");
        updateControls();
        return completed(PageResults.ok(Unit.DONE));
    }

    private CompletionStage<Result<Unit>> saveFormally() {
        CompletableFuture<Result<Unit>> answer = new CompletableFuture<>();
        OperationId operation = new OperationId(UUID.randomUUID());
        DraftMark submitted = editing.drafts().submitMark();
        long generation = loadGeneration;
        saving = true;
        updateControls();
        status.setText("正在保存页稿…");
        CompletionStage<Result<PageSaveOutcome>> result;
        try {
            result = service.save(editing, operation, null);
            if (result == null) {
                result = CompletableFuture.completedFuture(PageResults.unknown(
                        "页面保存没有返回结果，保留原操作号"));
            }
        } catch (RuntimeException failure) {
            result = CompletableFuture.completedFuture(PageResults.unknown(
                    "页面保存结果不明，保留原操作号"));
        }
        result.whenComplete((value, failure) -> onFx(() ->
                acceptSaveOutcome(answer, generation, operation, submitted, value, failure)));
        return answer;
    }

    private void reconcilePending() {
        if (pendingOperation == null || editing == null || saving || savingDraft) return;
        OperationId operation = pendingOperation;
        DraftMark submitted = pendingSubmitted;
        PageEditing snapshot = editing;
        long generation = loadGeneration;
        saving = true;
        updateControls();
        status.setText("正在按原操作号核对保存结果…");
        CompletionStage<Result<PageSaveOutcome>> result;
        try {
            result = service.reconcileSaved(snapshot, operation, submitted);
            if (result == null) {
                result = CompletableFuture.completedFuture(PageResults.unknown(
                        "回执查询没有返回结果，保留原操作号"));
            }
        } catch (RuntimeException failure) {
            result = CompletableFuture.completedFuture(PageResults.unknown(
                    "回执查询失败，保留原操作号"));
        }
        result.whenComplete((value, failure) -> onFx(() ->
                acceptSaveOutcome(new CompletableFuture<>(), generation, operation,
                        submitted, value, failure)));
    }

    private void acceptSaveOutcome(CompletableFuture<Result<Unit>> answer, long generation,
                                    OperationId operation, DraftMark submitted,
                                    Result<PageSaveOutcome> result, Throwable failure) {
        if (generation != loadGeneration || disposed || editing == null) {
            answer.complete(PageResults.failed(Code.STATE_CONFLICT, "页稿已切换"));
            return;
        }
        Result<PageSaveOutcome> actual = failure != null || result == null
                ? PageResults.unknown("页面保存结果未确认，保留原操作号") : result;
        if (actual.status() == Status.UNKNOWN) {
            pendingOperation = operation;
            pendingSubmitted = submitted;
            saving = false;
            status.setText("保存结果未确认，请按原操作号核对后再离开");
            updateControls();
            answer.complete(PageResults.<Unit>unknown("页面保存结果未确认，保留原操作号"));
            return;
        }
        if (actual.status() != Status.OK) {
            pendingOperation = null;
            pendingSubmitted = null;
            saving = false;
            status.setText("页稿保存未成功：" + problemText(actual, null));
            updateControls();
            answer.complete(PageResults.copyFailure(actual));
            return;
        }
        PageEditing beforeRebase = editing;
        CompletionStage<Result<PageEditing>> rebased;
        try {
            rebased = service.rebaseAfterSave(beforeRebase, actual.value());
            if (rebased == null) {
                rebased = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "重新绑定页面没有返回结果"));
            }
        } catch (RuntimeException rebindFailure) {
            rebased = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "重新绑定页面失败"));
        }
        rebased.whenComplete((bound, rebindFailure) -> onFx(() -> {
            if (generation != loadGeneration || disposed || editing == null) {
                answer.complete(PageResults.failed(Code.STATE_CONFLICT, "页稿已切换"));
                return;
            }
            saving = false;
            if (rebindFailure != null || bound == null || bound.status() != Status.OK) {
                pendingOperation = operation;
                pendingSubmitted = submitted;
                status.setText("页稿已保存，但重新绑定新基准失败；请按原操作号核对："
                        + problemText(bound, rebindFailure));
                updateControls();
                answer.complete(PageResults.<Unit>unknown("页稿已保存，但新基准尚未绑定"));
                return;
            }
            pendingOperation = null;
            pendingSubmitted = null;
            PageEditing fetched = bound.value();
            if (editing == beforeRebase) {
                editing = fetched;
            } else {
                PageEditing latest = editing;
                editing = new PageEditing(latest.session(), fetched.base(), null,
                        fetched.linkRevision(), latest.keepFrom(), latest.name(), latest.layout(),
                        latest.drafts());
            }
            applyFormFields();
            rememberSavedLocation();
            updateSlots();
            refreshPreview();
            status.setText(dirty() ? "保存成功，但保存期间有新修改，请再次保存" : "页稿已保存");
            updateControls();
            answer.complete(PageResults.ok(Unit.DONE));
        }));
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        if (disposed) return completed(PageResults.ok(Leave.CLEAN));
        if (loading) return completed(PageResults.<Leave>unknown("页稿仍在读取"));
        if (saving || savingDraft) return completed(PageResults.<Leave>unknown("页稿正在保存"));
        if (pendingOperation != null) {
            return completed(PageResults.<Leave>unknown("上次保存结果尚未确认，请先核对原操作号"));
        }
        if (!dirty()) return completed(PageResults.ok(Leave.CLEAN));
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
                if (Boolean.TRUE.equals(confirmed.value())) {
                    return PageResults.ok(Leave.DISCARD);
                }
                return PageResults.ok(Leave.CANCEL);
            });
        });
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (editing == null || discarded) return completed(PageResults.ok(Unit.DONE));
        if (pendingOperation != null) {
            return completed(PageResults.<Unit>unknown("上次保存结果尚未确认，请先核对原操作号"));
        }
        PageEditing snapshot = editing;
        long generation = loadGeneration;
        CompletionStage<Result<Unit>> result;
        try {
            result = snapshot.drafts().discard(snapshot.session());
            if (result == null) {
                result = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "放弃草稿没有返回结果"));
            }
        } catch (RuntimeException failure) {
            result = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "放弃草稿失败"));
        }
        return result.whenComplete((discardResult, failure) -> {
            if (discardResult != null && discardResult.status() == Status.OK) {
                onFx(() -> {
                    if (generation == loadGeneration && editing != null
                            && editing.drafts() == snapshot.drafts() && !disposed) {
                        discarded = true;
                        history.clear();
                        status.setText("草稿已放弃");
                        updateControls();
                    }
                });
            }
        });
    }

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
        if (disposed || loading) return;
        if (editing == null) load(target);
    }

    @Override
    public void deactivate() {
        // Drafts remain B's responsibility; the tab stays alive and keeps its sequence.
    }

    @Override
    public boolean dirty() {
        return !disposed && !discarded && editing != null && editing.drafts().dirty();
    }

    @Override
    public Set<TabAction> enabled() {
        if (editing == null || disposed) return Set.of();
        var actions = EnumSet.of(TabAction.SAVE);
        if (history.canUndo()) actions.add(TabAction.UNDO);
        if (history.canRedo()) actions.add(TabAction.REDO);
        return actions;
    }

    @Override
    public void close() {
        disposed = true;
        loadGeneration++;
        previewGeneration++;
        updateControls();
    }

    private void rememberDraft(Location current) {
        if (editing == null) return;
        location = new Location(current.view(), current.session(), current.asset(), current.exact(),
                current.compareWith(), editing.drafts().draftId(), current.position(),
                current.linkPosition(), current.task(), current.candidate(), current.plan(),
                current.step());
    }

    private void rememberSavedLocation() {
        if (editing == null || editing.base() == null) return;
        location = new Location(View.PAGE, location.session(), editing.base().asset(),
                editing.base(), null, editing.drafts().draftId(), location.position(),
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
        String asset = ref.asset().toString();
        String version = ref.version().toString();
        if (asset.length() > 18) asset = asset.substring(0, 18) + "…";
        if (version.length() > 18) version = version.substring(0, 18) + "…";
        return asset + "\n" + version;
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

    private record FrameChoice(Summary summary) {
        @Override
        public String toString() {
            return summary.name() + " · 第" + summary.currentVersionNumber() + "版";
        }
    }
}
