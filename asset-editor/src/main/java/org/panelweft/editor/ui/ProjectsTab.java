package org.panelweft.editor.ui;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import org.panelweft.api.Code;
import org.panelweft.api.ProjectInfo;
import org.panelweft.api.Result;
import org.panelweft.api.Unit;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.model.ProjectForm;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.ProjectEntryController;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Leave;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Ui;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;
import org.panelweft.ui.WorkspaceTab;

/**
 * Project list, new-project form and UNKNOWN verification inside the workbench.
 * JavaFX controls are created lazily in content() so controller tests stay headless.
 */
public final class ProjectsTab implements WorkspaceTab {
    private final ProjectEntryController controller;
    private VBox root;
    private Label currentLabel;
    private Label statusLabel;
    private TextField nameField;
    private TextField descriptionField;
    private TextField directoryField;
    private CheckBox autoOpenBox;
    private ListView<ProjectInfo> recentList;
    private Button createButton;
    private Button verifyButton;
    private Button openDirectoryButton;
    private Button refreshButton;
    private Path chosenDirectory;
    private boolean closed;

    public ProjectsTab(EditorServices services, Workbench workbench, UiScheduler ui) {
        this.controller = new ProjectEntryController(services.projects(), workbench, ui, this::onControllerChanged);
    }

    public ProjectEntryController controller() {
        return controller;
    }

    private void onControllerChanged() {
        if (root != null && !closed) refresh();
    }

    @Override
    public Node content() {
        if (root == null) build();
        return root;
    }

    private void build() {
        root = new VBox(12);
        root.getStyleClass().add("projects");
        currentLabel = Ui.label("", "subtitle");
        var header = Ui.row(10, Icon.PROJECT.node(20),
                new VBox(4, Ui.label("PanelWeft", "headline"), currentLabel));

        nameField = new TextField();
        nameField.setPromptText("项目名称（必填）");
        descriptionField = new TextField();
        descriptionField.setPromptText("简介（可选）");
        directoryField = new TextField();
        directoryField.setEditable(false);
        directoryField.setPromptText("项目目录（选择一个空文件夹）");
        var chooseButton = Ui.button("选择目录…", Icon.FOLDER, this::chooseDirectory);
        HBox.setHgrow(directoryField, Priority.ALWAYS);
        autoOpenBox = new CheckBox("创建后打开");
        createButton = Ui.button("创建", Icon.PLUS, this::create);
        createButton.getStyleClass().add("primary");
        verifyButton = Ui.button("核对原创建结果", Icon.CHECK, this::verifyCreation);
        verifyButton.setVisible(false);
        verifyButton.managedProperty().bind(verifyButton.visibleProperty());
        var createRow = Ui.row(8, autoOpenBox, createButton, verifyButton);

        recentList = new ListView<>();
        recentList.setPlaceholder(Ui.label("暂无可打开的项目", "muted"));
        recentList.setCellFactory(ignored -> new ProjectRow());
        VBox.setVgrow(recentList, Priority.ALWAYS);

        openDirectoryButton = Ui.button("打开目录…", Icon.FOLDER, this::openDirectory);
        refreshButton = Ui.icon(Icon.REFRESH, "刷新最近项目与当前项目", () -> {
            controller.refreshRecent();
            controller.syncCurrent();
        });
        var bar = Ui.toolbar(Ui.label("最近项目", "section"), Ui.spacer(), refreshButton, openDirectoryButton);

        statusLabel = Ui.label("", "muted");
        statusLabel.setWrapText(true);

        root.getChildren().addAll(header, Ui.label("新建项目", "section"), nameField, descriptionField,
                new HBox(8, directoryField, chooseButton), createRow, bar, recentList, statusLabel);
        refresh();
    }

    private void chooseDirectory() {
        var chooser = new DirectoryChooser();
        chooser.setTitle("选择空项目文件夹");
        var folder = root.getScene() == null ? null : chooser.showDialog(root.getScene().getWindow());
        if (folder != null) {
            chosenDirectory = folder.toPath();
            directoryField.setText(chosenDirectory.toString());
            refresh();
        }
    }

    private void create() {
        var form = new ProjectForm(nameField == null ? "" : nameField.getText(),
                descriptionField == null ? "" : descriptionField.getText(),
                chosenDirectory, autoOpenBox != null && autoOpenBox.isSelected());
        controller.create(form).whenComplete((result, error) -> {
            if (root == null || closed) return;
            if (error == null && result != null && result.status() == org.panelweft.api.Status.OK) {
                nameField.clear();
                descriptionField.clear();
                directoryField.clear();
                chosenDirectory = null;
            }
            refresh();
        });
        refresh();
    }

    private void verifyCreation() {
        var pending = controller.pendingCreation();
        if (pending != null) {
            controller.verifyCreation(pending);
            refresh();
        } else if (controller.openPending()) {
            controller.verifyOpen();
            refresh();
        }
    }

    private void openDirectory() {
        var chooser = new DirectoryChooser();
        chooser.setTitle("打开项目文件夹");
        var folder = root.getScene() == null ? null : chooser.showDialog(root.getScene().getWindow());
        if (folder != null) {
            controller.open(null, folder.toPath());
            refresh();
        }
    }

    private void open(ProjectInfo info) {
        controller.open(info.id(), info.directory());
        refresh();
    }

    private void refresh() {
        if (root == null || closed) return;
        var session = controller.currentSession();
        currentLabel.setText(session == null ? "未打开项目"
                : "当前项目：" + controller.currentProjectName() + "（" + EditorText.shortId(session.project().value()) + "）");
        recentList.getItems().setAll(controller.recent());
        recentList.refresh();
        boolean pending = controller.hasPendingCreation();
        verifyButton.setVisible(pending || controller.openPending());
        verifyButton.setText(pending ? "核对原创建结果" : "核对当前项目");
        createButton.setDisable(controller.creationInFlight() || controller.openInFlight());
        createButton.setText(pending ? "核对原创建结果" : "创建");
        nameField.setEditable(!pending);
        String status = controller.lastMessage();
        boolean error = false;
        if (status == null || status.isBlank()) {
            if (controller.recentProblem() != null) {
                status = "最近项目读取失败：" + EditorText.describe(controller.recentProblem());
                error = true;
            } else if (controller.recentLoading()) status = "正在读取最近项目…";
            else status = "";
        } else if (controller.lastProblem() != null) {
            error = true;
        }
        statusLabel.setText(status);
        statusLabel.getStyleClass().removeAll("muted", "error");
        statusLabel.getStyleClass().add(error ? "error" : "muted");
    }

    private final class ProjectRow extends ListCell<ProjectInfo> {
        @Override
        protected void updateItem(ProjectInfo item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            setText(null);
            if (empty || item == null) return;
            var name = Ui.label(item.name(), "project-name");
            name.setTooltip(new Tooltip(item.name() + " · " + item.id().value()));
            var path = Ui.label(item.directory().toString(), "muted");
            var text = new VBox(2, name, path);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            boolean active = controller.currentSession() != null
                    && controller.currentSession().project().equals(item.id());
            var badges = Ui.row(6, Ui.label(EditorText.shortId(item.id().value()), "muted"));
            if (active) badges.getChildren().add(Ui.badge("当前", "accent"));
            if (!item.writable()) badges.getChildren().add(Ui.badge("只读", "warning"));
            var open = Ui.button(active ? "当前项目" : item.writable() ? "打开" : "只读",
                    item.writable() && !active ? Icon.ARROW : Icon.FOLDER, () -> ProjectsTab.this.open(item));
            open.setDisable(active || !item.writable());
            open.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
            var row = new HBox(10, Icon.PROJECT.node(), text, badges, open);
            row.setAlignment(Pos.CENTER_LEFT);
            setGraphic(row);
        }
    }

    @Override
    public Location location() {
        return new Location(View.PROJECTS, controller.currentSession(), null, null, null, null,
                null, null, null, null, null, null);
    }

    @Override
    public void activate(Location target) {
        if (closed) return;
        controller.syncCurrent();
        controller.refreshRecent();
    }

    @Override public void deactivate() { }

    private boolean formDirty() {
        if (root == null) return false;
        return (nameField != null && !nameField.getText().isBlank())
                || (descriptionField != null && !descriptionField.getText().isBlank())
                || chosenDirectory != null;
    }

    @Override
    public boolean dirty() {
        return controller.hasUnresolvedOperation() || formDirty();
    }

    @Override
    public Set<TabAction> enabled() {
        return Set.of();
    }

    @Override
    public CompletionStage<Result<Unit>> execute(TabAction action) {
        return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "项目页不支持此命令"));
    }

    @Override
    public CompletionStage<Result<Leave>> requestLeave() {
        if (controller.hasUnresolvedOperation()) return EditorResults.completed(EditorResults.ok(Leave.CANCEL));
        if (formDirty()) return EditorResults.completed(EditorResults.ok(Leave.DISCARD));
        return EditorResults.completed(EditorResults.ok(Leave.CLEAN));
    }

    @Override
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (controller.hasUnresolvedOperation()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "创建或打开结果待核对"));
        }
        if (root != null) {
            nameField.clear();
            descriptionField.clear();
            directoryField.clear();
        }
        chosenDirectory = null;
        controller.clearForm();
        refresh();
        return EditorResults.completed(EditorResults.ok(Unit.DONE));
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        controller.close();
    }
}
