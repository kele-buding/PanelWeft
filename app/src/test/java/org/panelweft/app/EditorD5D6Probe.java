package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.Tab;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.NovelEditorPane;
import org.panelweft.editor.ui.NovelImportPane;
import org.panelweft.editor.ui.ReferencePickerPane;
import org.panelweft.editor.ui.ScriptEditorPane;
import org.panelweft.editor.ui.ShotEditorPane;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Typography;
import org.panelweft.ui.View;
import org.panelweft.ui.WorkspaceTab;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/**
 * Real formal-workbench acceptance for role A's D5~D6 features. Uses the production
 * launcher, per-project Desktop windows, FxWorkbench, EditTab, LibraryTab, editors and
 * real SQLite projects. Only the native file chooser is supplied at the selection boundary.
 *
 * Run phase1 with a fresh directory, then run phase2 in a separate JVM against the same
 * directory to verify assets/script/shots after restarting the application.
 */
public final class EditorD5D6Probe {
    private static final String BOOK = "雾港来信";
    private static final String ORIGINAL = "雨停时，灯塔还亮着。\n林遥摊开航海图，在小岛的背面找到了旧邮局。";
    private static final String REVISED = ORIGINAL + "\n窗里有人朝她挥了挥手。";
    private static final String SCRIPT = "试镜剧本";
    private static final String SHOT_A = "雨夜入站";
    private static final String SHOT_B = "检票口";

    private final Path out;
    private final Path home;
    private final Path root;
    private Stage launcher;
    private Desktop desktop;
    private ProjectRuntime catalog;
    private Desktop.ProjectWindow project;
    private Stage stage;

    private EditorD5D6Probe(Path out) throws Exception {
        this.out = Files.createDirectories(out);
        this.home = Files.createDirectories(out.resolve("home"));
        this.root = Files.createDirectories(out.resolve("space"));
    }

    private void start() throws Exception {
        catalog = new ProjectRuntime(home, List.of());
        var settings = LocalState.read(home.resolve("desktop.properties"));
        change(() -> {
            Thread.currentThread().setUncaughtExceptionHandler((thread, error) -> {
                error.printStackTrace();
            });
            launcher = new Stage();
            desktop = new Desktop(launcher, home, catalog, settings);
            desktop.start();
        });
        until(launcher::isShowing);
    }

    private void stop() throws Exception {
        change(desktop::close);
        desktop.awaitDisposal();
        change(() -> check(javafx.stage.Window.getWindows().isEmpty(), "窗口未全部关闭"));
    }

    private void shot(String name) throws Exception {
        var image = fx(() -> raster(stage.getScene().snapshot(null)));
        ImageIO.write(image, "png", out.resolve("d5d6-" + name + ".png").toFile());
        System.out.println("captured " + name + " " + image.getWidth() + "x" + image.getHeight());
    }

    private Node content() { return active(project).content(); }

    private int edits(Desktop.ProjectWindow window) {
        return (int) window.host().tabs().getTabs().stream()
                .filter(tab -> tab.getUserData() instanceof EditTab).count();
    }

    private TreeCell<?> treeCell(String name) {
        var node = stage.getScene().lookup("#asset-tree");
        if (!(node instanceof TreeView<?> tree)) return null;
        return tree.lookupAll(".tree-cell").stream()
                .filter(n -> n instanceof TreeCell<?> c && !c.isEmpty()
                        && c.lookup(".tree-asset") instanceof Label title && name.equals(title.getText()))
                .map(TreeCell.class::cast).findFirst().orElse(null);
    }

    private static <T extends Node> T findNode(Node root, Class<T> type) {
        for (Node node : root.lookupAll("*")) if (type.isInstance(node)) return type.cast(node);
        return null;
    }

    private static Button findButton(Node root, String text) {
        return root.lookupAll(".button").stream()
                .filter(n -> n instanceof Button b && text.equals(b.getText()) && b.isVisible() && !b.isDisabled())
                .map(Button.class::cast).findFirst().orElse(null);
    }

    private void press(String text) throws Exception {
        until(() -> {
            var button = findButton(content(), text);
            return button != null && button.getWidth() > 0;
        });
        change(() -> {
            var button = findButton(content(), text);
            check(button != null, "无法点击按钮 " + text);
            button.fire();
        });
    }

    private List<TextArea> editableAreas() {
        return content().lookupAll(".text-area").stream()
                .filter(n -> n instanceof TextArea area && area.isEditable() && !area.isDisabled())
                .map(TextArea.class::cast).toList();
    }

    private TextField fieldByPrompt(String prompt) {
        return content().lookupAll(".text-field").stream()
                .filter(n -> n instanceof TextField field && prompt.equals(field.getPromptText()))
                .map(TextField.class::cast).findFirst().orElse(null);
    }

    private EditTab openFromTree(String name) throws Exception {
        input(stage, "asset-search", name);
        until(() -> treeCell(name) != null);
        change(() -> treeCell(name).fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5,
                MouseButton.PRIMARY, 2, false, false, false, false, false, false, false, false, false, true, null)));
        until(() -> active(project) instanceof EditTab edit && edit.ready() && edit.baseRef() != null
                && edit.displayTitle().startsWith(name));
        return fx(() -> (EditTab) active(project));
    }

    private void createFromSideMenu(String item) throws Exception {
        until(() -> stage.getScene().lookup("#library-new") instanceof MenuButton);
        change(() -> {
            var menu = (MenuButton) node(stage, "#library-new");
            menu.show();
            menu.getItems().stream().filter(i -> item.equals(i.getText())).findFirst()
                    .orElseThrow(() -> new AssertionError("缺少新建菜单项 " + item)).fire();
            menu.hide();
        });
    }

    private Tab tabOf(WorkspaceTab page) {
        return project.host().tabs().getTabs().stream().filter(t -> t.getUserData() == page).findFirst()
                .orElseThrow(() -> new AssertionError("找不到标签"));
    }

    private void selectTab(WorkspaceTab page) throws Exception {
        var tab = tabOf(page);
        change(() -> project.host().tabs().getSelectionModel().select(tab));
    }

    private void closeSelectedTab() throws Exception {
        change(() -> {
            var tab = project.host().tabs().getSelectionModel().getSelectedItem();
            Event.fireEvent(tab, new Event(Tab.TAB_CLOSE_REQUEST_EVENT));
        });
    }

    private void answer(String button) throws Exception {
        until(() -> owned(stage) != null);
        var dialog = fx(() -> owned(stage));
        change(() -> {
            var target = findButton(dialog.getScene().getRoot(), button);
            check(target != null, "缺少对话框按钮 " + button);
            target.fire();
        });
    }

    private Query query() { return new Query(project.context().session(), java.util.UUID.randomUUID()); }

    private List<TextArea> areas() throws Exception {
        until(() -> !editableAreas().isEmpty());
        return fx(this::editableAreas);
    }

    private void pick(String buttonText, String assetName) throws Exception {
        press(buttonText);
        until(() -> findNode(content(), ReferencePickerPane.class) != null);
        var pane = fx(() -> findNode(content(), ReferencePickerPane.class));
        change(() -> {
            var search = pane.lookupAll(".text-field").stream().map(n -> (TextField) n)
                    .filter(f -> "按资产名称查找".equals(f.getPromptText())).findFirst().orElseThrow();
            search.setText(assetName);
            search.fireEvent(new ActionEvent());
        });
        until(() -> assetList(pane).getItems().stream().anyMatch(s -> assetName.equals(s.name())));
        change(() -> {
            var list = assetList(pane);
            list.getSelectionModel().select(list.getItems().stream()
                    .filter(s -> assetName.equals(s.name())).findFirst().orElseThrow());
        });
        var versions = versionList(pane);
        until(() -> !versions.getItems().isEmpty());
        change(() -> versions.getSelectionModel().select(0));
        until(() -> {
            var confirm = findButton(pane, "选定");
            return confirm != null && !confirm.isDisabled();
        });
        change(() -> findButton(pane, "选定").fire());
        until(() -> findNode(content(), ReferencePickerPane.class) == null);
    }

    @SuppressWarnings("unchecked")
    private ListView<Summary> assetList(ReferencePickerPane pane) {
        return (ListView<Summary>) pane.lookupAll(".list-view").stream()
                .filter(n -> n instanceof ListView<?> l && "选择图片".equals(l.getAccessibleText()))
                .findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private ListView<VersionInfo> versionList(ReferencePickerPane pane) {
        return (ListView<VersionInfo>) pane.lookupAll(".list-view").stream()
                .filter(n -> n instanceof ListView<?> l && "选择图片版本".equals(l.getAccessibleText()))
                .findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private ListView<ShotRow> shotRows() {
        return (ListView<ShotRow>) content().lookupAll(".list-view").stream()
                .filter(n -> n instanceof ListView<?> l && l.getPlaceholder() instanceof Label label
                        && label.getText().contains("尚无分镜"))
                .findFirst().orElseThrow();
    }

    private void phase1() throws Exception {
        change(() -> {
            Thread.currentThread().setUncaughtExceptionHandler((thread, error) -> error.printStackTrace());
        });
        start();
        // Start the formal workbench from the launcher with the sample project.
        until(() -> launcher.getScene().lookup("#sample-project") != null);
        click(launcher, "#sample-project");
        until(() -> owned(launcher) != null);
        var dialog = fx(() -> owned(launcher));
        input(dialog, "sample-parent", root.toString());
        until(() -> !node(dialog, "#sample-submit").isDisabled());
        click(dialog, "#sample-submit");
        until(() -> desktop.windows().size() == 1);
        project = fx(() -> desktop.windows().getFirst());
        stage = project.stage();
        until(() -> active(project) instanceof OverviewTab);
        size(stage, 1280, 800);
        change(() -> {
            project.host().showLibrary();
            project.host().panes().left(true);
        });
        until(() -> stage.getScene().lookup("#side-library") != null
                && stage.getScene().lookup("#asset-search") != null);

        // 1. Open character/scene/prop editors from the asset library, then refocus the first.
        var charTab = openFromTree("林遥");
        check(charTab.controller() != null && charTab.controller().kind() == Kind.CHARACTER, "角色编辑器");
        var sceneTab = openFromTree("灯塔湾");
        check(sceneTab.controller() != null && sceneTab.controller().kind() == Kind.SCENE, "场景编辑器");
        var propTab = openFromTree("铜铃");
        check(propTab.controller() != null && propTab.controller().kind() == Kind.PROP, "道具编辑器");
        int before = fx(() -> edits(project));
        selectTab(charTab);
        var again = openFromTree("林遥");
        check(fx(() -> again == charTab && edits(project) == before), "再次打开角色未复用已有标签");
        System.out.println("1 PASS 资产库打开角色/场景/道具编辑器，再次打开同一资产定位到已有标签");

        // 2. Import a novel through the workbench import menu, locate and edit a chapter, save.
        var file = Files.writeString(root.resolve(BOOK + ".txt"), ORIGINAL, StandardCharsets.UTF_8);
        change(() -> {
            var menu = node(stage, "#side-library").lookupAll(".menu-button").stream()
                    .filter(n -> n instanceof MenuButton m && m.getText().equals("导入"))
                    .map(MenuButton.class::cast).findFirst().orElseThrow();
            menu.getItems().stream().filter(i -> i.getText().equals("导入原文…")).findFirst().orElseThrow().fire();
        });
        until(() -> active(project) instanceof org.panelweft.editor.ui.LibraryTab
                && findNode(content(), NovelImportPane.class) != null);
        var importer = fx(() -> findNode(content(), NovelImportPane.class));
        check(ORIGINAL.equals(ok(fx(() -> {
            importer.controller().chooseFile(file);
            return importer.controller().readSource();
        }))), "UTF-8 原文读取不一致");
        until(() -> {
            var areas = content().lookupAll(".text-area").stream()
                    .filter(n -> n instanceof TextArea t && !t.isEditable()).map(TextArea.class::cast).toList();
            return !areas.isEmpty() && ORIGINAL.equals(areas.getFirst().getText());
        });
        press("确认导入");
        until(() -> active(project) instanceof EditTab edit && edit.novelController() != null
                && edit.ready() && edit.baseRef() != null && !edit.dirty());
        var novelTab = fx(() -> (EditTab) active(project));
        var novelBase = fx(novelTab::baseRef);
        change(() -> {
            var title = content().lookupAll(".text-field").stream().map(n -> (TextField) n)
                    .filter(f -> f.isEditable() && "第一章".equals(f.getText())).findFirst().orElse(null);
            if (title != null) title.setText("第一章 初航");
            var body = content().lookupAll(".text-area").stream().map(n -> (TextArea) n)
                    .filter(TextArea::isEditable).findFirst().orElseThrow();
            body.setText(REVISED);
        });
        press("保存");
        until(() -> !novelTab.dirty() && novelTab.baseRef() != null
                && !novelBase.equals(novelTab.baseRef()) && !novelTab.leaveBlocked());
        var novelSaved = ok(project.runtime().queries().summary(query(), novelBase.asset()));
        var novelContent = (NovelContent) ok(project.runtime().queries().detail(query(), novelSaved.current())).content();
        check(novelContent.chapters().size() == 1
                && "第一章 初航".equals(novelContent.chapters().getFirst().title())
                && REVISED.equals(chapterText(project, novelContent.chapters().getFirst().chapter())),
                "导入原文的章节编辑未保存");
        System.out.println("2 PASS 导入小说、定位并编辑章节、保存");

        // 3. Create, edit and save a script; reopen and verify content.
        int editsBeforeScript = fx(() -> edits(project));
        createFromSideMenu("新建脚本");
        until(() -> active(project) instanceof EditTab edit && edit.scriptController() != null
                && edit.scriptController().loaded() && edit.ready());
        var scriptTab = fx(() -> (EditTab) active(project));
        check(fx(() -> edits(project)) == editsBeforeScript + 1, "未打开新的剧本编辑器");
        change(() -> {
            var name = fieldByPrompt("脚本名称");
            check(name != null && name.isEditable(), "缺少剧本名称字段");
            name.setText(SCRIPT);
            var areas = editableAreas();
            check(areas.size() >= 3, "缺少剧本内容字段");
            areas.get(0).setText("雨夜抵达旧站");
            areas.get(1).setText("小安推开站门");
        });
        press("保存");
        until(() -> !scriptTab.dirty() && scriptTab.baseRef() != null && !scriptTab.leaveBlocked());
        var scriptRef = fx(scriptTab::baseRef);
        var scriptText = (TextContent) ok(project.runtime().queries().detail(query(), scriptRef)).content();
        check(SCRIPT.equals(ok(project.runtime().queries().summary(query(), scriptRef.asset())).name())
                && "雨夜抵达旧站".equals(scriptText.text()) && "小安推开站门".equals(scriptText.action()),
                "剧本保存内容不符");
        // Switch away and reopen from the asset library: same tab, saved content.
        selectTab(novelTab);
        int scriptsBefore = fx(() -> edits(project));
        var scriptAgain = openFromTree(SCRIPT);
        check(fx(() -> scriptAgain == scriptTab && edits(project) == scriptsBefore), "重新打开剧本未复用标签");
        check(fx(() -> fieldByPrompt("脚本名称").getText().equals(SCRIPT)
                && editableAreas().get(0).getText().equals("雨夜抵达旧站")),
                "重新打开剧本内容不符");
        shot("script");
        System.out.println("3 PASS 创建、编辑、保存剧本，重新打开核对内容");

        // 4. Create/edit several shots, reorder and save; reopen and verify order.
        createFromSideMenu("新建分镜");
        until(() -> active(project) instanceof EditTab edit && edit.shotController() != null
                && edit.shotController().loaded() && edit.ready() && !edit.leaveBlocked());
        var shotTab = fx(() -> (EditTab) active(project));
        change(() -> {
            var name = fieldByPrompt("分镜名称");
            check(name != null && name.isEditable(), "缺少分镜名称字段");
            name.setText(SHOT_A);
            var areas = editableAreas();
            check(areas.size() >= 3, "缺少分镜内容字段");
            areas.get(0).setText("站台远景，邮差背对镜头。");
        });
        press("添加到末尾");
        until(() -> "新分镜".equals(fieldByPrompt("分镜名称").getText()));
        change(() -> {
            fieldByPrompt("分镜名称").setText(SHOT_B);
            var areas = editableAreas();
            areas.get(0).setText("检票特写，车票递到窗口。");
        });
        press("上移");
        until(() -> {
            var rows = shotTab.shotController().state().rows().stream().map(ShotRow::name).toList();
            return rows.size() >= 2 && rows.getLast().equals(SHOT_A) && rows.get(rows.size() - 2).equals(SHOT_B);
        });
        shot("shot-edit");
        size(stage, 880, 640);
        change(() -> {
            var generate = (Button) content().lookup("#shot-generate");
            check(generate.isDisabled() && content().lookupAll(".label").stream().anyMatch(
                    n -> n instanceof Label l && l.isVisible() && l.getText().contains("请先保存所选分镜")),
                    "未保存分镜必须提示先保存");
            for (var action : List.of(generate, findButton(content(), "保存"), findButton(content(), "添加到末尾"))) {
                check(action.getWidth() >= action.prefWidth(-1) - 1, "分镜操作被截断 " + action.getText());
            }
        });
        shot("shot-narrow");
        size(stage, 1280, 800);
        press("保存");
        until(() -> !shotTab.dirty() && shotTab.baseRef() != null && !shotTab.leaveBlocked());
        until(() -> findButton(content(), "生成画格") != null);
        var order = ok(project.runtime().structures().order(query(), OrderKind.SHOTS));
        check(order.members().size() >= 2, "分镜全序成员不足");
        check(shotName(order.members().getLast()).equals(SHOT_A)
                && shotName(order.members().get(order.members().size() - 2)).equals(SHOT_B),
                "保存后的分镜顺序不符");
        closeSelectedTab();
        until(() -> active(project) != shotTab);
        var shotAgain = openFromTree(SHOT_A);
        until(() -> shotAgain.shotController() != null && shotAgain.shotController().loaded()
                && shotAgain.shotController().state().selectedRow() != null
                && SHOT_A.equals(shotAgain.shotController().state().selectedRow().name()));
        check(fx(() -> {
            var rows = shotAgain.shotController().state().rows().stream().map(ShotRow::name).toList();
            return rows.subList(rows.size() - 2, rows.size()).equals(List.of(SHOT_B, SHOT_A));
        }),
                "重开分镜顺序不符");
        System.out.println("4 PASS 创建和编辑多个分镜，调整顺序并保存，重开核对顺序");

        // 5. Add character/scene/script source assets to the shot, save and verify after reopen.
        until(() -> content().lookupAll(".list-view").stream().anyMatch(n -> n instanceof ListView<?> l
                && l.getPlaceholder() instanceof Label label && label.getText().contains("尚无分镜")));
        change(() -> {
            var list = shotRows();
            var row = list.getItems().stream().filter(r -> SHOT_A.equals(r.name())).findFirst().orElseThrow();
            list.getSelectionModel().select(row);
        });
        until(() -> {
            var selected = shotAgain.shotController().state().selectedRow();
            return selected != null && SHOT_A.equals(selected.name())
                    && SHOT_A.equals(fieldByPrompt("分镜名称").getText());
        });
        pick("添加角色引用…", "林遥");
        pick("添加场景引用…", "灯塔湾");
        pick("关联脚本…", "退潮前后");
        until(() -> {
            var selected = shotAgain.shotController().state().selectedRow();
            return selected != null && selected.references().size() >= 2 && selected.scriptRef() != null;
        });
        press("保存");
        until(() -> !shotAgain.dirty() && !shotAgain.leaveBlocked());
        var shotRow = fx(() -> shotAgain.shotController().state().rows().stream()
                .filter(r -> SHOT_A.equals(r.name())).findFirst().orElseThrow());
        var shotDetail = ok(project.runtime().queries().detail(query(), shotRow.base()));
        check(hasLink(shotDetail.effective(), Use.CHARACTER, Kind.CHARACTER, "林遥")
                && hasLink(shotDetail.effective(), Use.SCENE, Kind.SCENE, "灯塔湾")
                && hasLink(shotDetail.effective(), Use.SCRIPT, Kind.SCRIPT, "退潮前后"),
                "分镜关联的角色/场景/脚本版本未保存");
        closeSelectedTab();
        until(() -> active(project) != shotAgain);
        var shotReopened = openFromTree(SHOT_A);
        until(() -> shotReopened.shotController() != null && shotReopened.shotController().loaded()
                && shotReopened.shotController().state().selectedRow() != null
                && SHOT_A.equals(shotReopened.shotController().state().selectedRow().name()));
        check(fx(() -> {
            var row = shotReopened.shotController().state().selectedRow();
            var rows = shotReopened.shotController().state().rows().stream().map(ShotRow::name).toList();
            return row.references().size() >= 2 && row.scriptRef() != null
                    && rows.subList(rows.size() - 2, rows.size()).equals(List.of(SHOT_B, SHOT_A));
        }),
                "重开后关联或顺序丢失");
        shot("shot-refs");
        System.out.println("5 PASS 为分镜选择角色/场景/脚本来源资产，重开核对关联与顺序");

        // 6. Switch between tabs; unsaved content survives.
        selectTab(charTab);
        until(() -> active(project) == charTab);
        change(() -> {
            var area = content().lookupAll(".text-area").stream().map(n -> (TextArea) n)
                    .filter(TextArea::isEditable).findFirst().orElseThrow();
            area.setText("尚未保存的设定内容");
        });
        until(charTab::dirty);
        selectTab(scriptTab);
        until(() -> active(project) == scriptTab);
        selectTab(charTab);
        until(() -> active(project) == charTab);
        check(fx(() -> {
            var area = content().lookupAll(".text-area").stream().map(n -> (TextArea) n)
                    .filter(TextArea::isEditable).findFirst().orElseThrow();
            return "尚未保存的设定内容".equals(area.getText()) && charTab.dirty();
        }), "切换标签后未保存内容丢失");
        System.out.println("6 PASS 多个标签间切换，切回后未保存内容仍在");

        // 7. Leave protection: cancel keeps input, discard drops the draft, keep persists it.
        closeSelectedTab();
        answer("取消");
        until(() -> owned(stage) == null);
        until(() -> project.host().tabs().getTabs().stream().allMatch(Tab::isClosable));
        check(fx(() -> project.host().tabs().getTabs().contains(tabOf(charTab)) && charTab.dirty()
                && content().lookupAll(".text-area").stream().map(n -> (TextArea) n).filter(TextArea::isEditable)
                .anyMatch(a -> "尚未保存的设定内容".equals(a.getText()))),
                "取消关闭后内容丢失");
        closeSelectedTab();
        answer("放弃修改");
        until(() -> !project.host().tabs().getTabs().contains(tabOfQuiet(charTab)));
        check(fx(() -> !project.host().tabs().getTabs().stream().anyMatch(t -> t.getUserData() == charTab)),
                "放弃修改后标签仍在");

        var keepTab = openFromTree("林遥");
        change(() -> {
            var area = content().lookupAll(".text-area").stream().map(n -> (TextArea) n)
                    .filter(TextArea::isEditable).findFirst().orElseThrow();
            area.setText("暂存的设定草稿");
        });
        until(keepTab::dirty);
        var keepDraftId = fx(keepTab::draftId);
        var keepAsset = fx(() -> keepTab.baseRef().asset());
        closeSelectedTab();
        answer("暂存草稿");
        until(() -> !project.host().tabs().getTabs().stream().anyMatch(t -> t.getUserData() == keepTab));
        var heads = ok(project.runtime().drafts().list(
                new Window(query(), 0, 50, null), keepAsset)).items();
        check(heads.stream().anyMatch(h -> h.id().equals(keepDraftId)), "暂存草稿未保存");
        System.out.println("7 PASS 未保存时关闭触发离开保护：取消保留、放弃丢弃、暂存保留草稿");

        // 8. Current and historical versions of the same asset never share a tab; historical is read-only.
        var currentTab = openFromTree("林遥");
        until(() -> active(project) == currentTab && !currentTab.dirty());
        var firstBase = fx(currentTab::baseRef);
        change(() -> {
            var area = content().lookupAll(".text-area").stream().map(n -> (TextArea) n)
                    .filter(TextArea::isEditable).findFirst().orElseThrow();
            area.setText("第二版海岛邮差设定");
        });
        press("保存");
        until(() -> !currentTab.dirty() && !currentTab.leaveBlocked()
                && currentTab.baseRef() != null && !currentTab.baseRef().equals(firstBase));
        var currentRef = fx(currentTab::baseRef);
        input(stage, "asset-search", "林遥");
        until(() -> treeCell("林遥") != null);
        change(() -> openMenu(treeCell("林遥"), "查看版本历史"));
        until(() -> active(project) instanceof org.panelweft.app.HistoryTab h
                && h.content().lookup("#history-versions") instanceof TableView<?>);
        @SuppressWarnings("unchecked")
        var table = (TableView<VersionInfo>) node(stage, "#history-versions");
        until(() -> table.getItems().stream().anyMatch(v -> v.ref().equals(firstBase)));
        change(() -> {
            var previous = table.getItems().stream().filter(v -> v.ref().equals(firstBase)).findFirst().orElseThrow();
            table.getSelectionModel().select(previous);
        });
        until(() -> active(project) instanceof org.panelweft.app.HistoryTab h
                && firstBase.equals(h.resumeAt().exact())
                && findButton(active(project).content(), "打开所选版本") != null
                && !findButton(active(project).content(), "打开所选版本").isDisabled());
        press("打开所选版本");
        until(() -> active(project) instanceof EditTab edit && edit != currentTab && edit.ready()
                && edit.isReadOnly() && firstBase.equals(edit.baseRef()));
        var historyTab = fx(() -> (EditTab) active(project));
        check(fx(() -> !historyTab.enabled().contains(TabAction.SAVE)
                && content().lookupAll(".text-area").stream().map(n -> (TextArea) n)
                .noneMatch(TextArea::isEditable)), "历史版本应只读");
        check(fx(() -> project.host().tabs().getTabs().stream()
                .filter(t -> t.getUserData() instanceof EditTab edit && !edit.isReadOnly()
                        && currentRef.asset().equals(edit.baseRef() == null ? null : edit.baseRef().asset()))
                .count() == 1), "当前版本与历史版本误用同一标签");
        closeSelectedTab();
        until(() -> !project.host().tabs().getTabs().stream().anyMatch(t -> t.getUserData() == historyTab));
        selectTab(currentTab);
        until(() -> active(project) == currentTab);
        check(fx(() -> !currentTab.isReadOnly() && currentRef.equals(currentTab.baseRef())),
                "当前可写编辑受到历史版本影响");
        shot("current");
        System.out.println("8 PASS 同一资产当前版与历史版分别打开，不误用同一标签，历史版本只读");
        shot("final");

        // Record the project location for the restarted JVM phase.
        Files.writeString(out.resolve("project.txt"), project.id().value() + "\n"
                + project.context().project().directory() + "\n");
        check(close(desktop, project), "清理后的项目窗口无法关闭");
        stop();
        System.out.println("PHASE1 PASS D5~D6 正式工作台实测（项目 " + project.id().value() + "）");
    }

    private Tab tabOfQuiet(WorkspaceTab page) {
        return project.host().tabs().getTabs().stream().filter(t -> t.getUserData() == page)
                .findFirst().orElse(null);
    }

    private boolean hasLink(List<Link> links, Use use, Kind kind, String name) {
        for (Link link : links) {
            if (link.use() != use) continue;
            try {
                var summary = ok(project.runtime().queries().summary(query(), link.input().asset()));
                if (summary.kind() == kind && name.equals(summary.name())) return true;
            } catch (RuntimeException ignored) {
                // continue
            }
        }
        return false;
    }

    private String shotName(AssetId asset) {
        return ok(project.runtime().queries().summary(query(), asset)).name();
    }

    private String chapterText(Desktop.ProjectWindow window, Ref chapter) {
        return ((TextContent) ok(window.runtime().queries().detail(query(), chapter)).content()).text();
    }

    private void phase2() throws Exception {
        var lines = Files.readAllLines(out.resolve("project.txt"));
        var directory = Path.of(lines.get(1));
        start();
        until(() -> launcher.getScene().lookup(".recent-projects") != null);
        var recent = (ListView<?>) node(launcher, ".recent-projects");
        until(() -> recent.getItems().stream().anyMatch(i -> i instanceof ProjectRuntime.Recent r
                && r.directory().equals(directory)));
        until(() -> recent.lookupAll(".list-cell").stream().anyMatch(n -> n instanceof ListCell<?> c
                && c.lookup(".recent-path") instanceof Label path && directory.toString().equals(path.getText())));
        change(() -> {
            var cell = recent.lookupAll(".list-cell").stream()
                    .filter(n -> n instanceof ListCell<?> c && c.lookup(".recent-path") instanceof Label path
                            && directory.toString().equals(path.getText()))
                    .map(ListCell.class::cast).findFirst().orElseThrow();
            var open = (Button) cell.lookup(".recent-action");
            check(open != null && !open.isDisabled(), "最近项目缺少打开按钮");
            open.fire();
        });
        until(() -> desktop.windows().size() == 1);
        project = fx(() -> desktop.windows().getFirst());
        stage = project.stage();
        until(() -> !project.host().tabs().getTabs().isEmpty());
        size(stage, 1280, 800);
        change(() -> project.host().showLibrary());
        change(() -> project.host().panes().left(true));
        until(() -> stage.getScene().lookup("#asset-search") != null);

        var scriptTab = openFromTree(SCRIPT);
        check(scriptTab.scriptController() != null && scriptTab.scriptController().loaded(), "重启后剧本无法重新打开");
        until(() -> fieldByPrompt("脚本名称") != null);
        check(fx(() -> SCRIPT.equals(fieldByPrompt("脚本名称").getText())
                && editableAreas().get(0).getText().equals("雨夜抵达旧站")), "重启后剧本内容不符");

        var shotTab = openFromTree(SHOT_A);
        until(() -> shotTab.shotController() != null && shotTab.shotController().loaded()
                && shotTab.shotController().state().selectedRow() != null
                && SHOT_A.equals(shotTab.shotController().state().selectedRow().name()));
        check(fx(() -> shotTab.shotController().state().rows().stream().map(ShotRow::name).toList()
                .subList(shotTab.shotController().state().rows().size() - 2,
                        shotTab.shotController().state().rows().size()).equals(List.of(SHOT_B, SHOT_A))),
                "重启后分镜顺序不符");
        var row = fx(() -> shotTab.shotController().state().selectedRow());
        var detail = ok(project.runtime().queries().detail(query(), row.base()));
        check(hasLink(detail.effective(), Use.CHARACTER, Kind.CHARACTER, "林遥")
                && hasLink(detail.effective(), Use.SCENE, Kind.SCENE, "灯塔湾")
                && hasLink(detail.effective(), Use.SCRIPT, Kind.SCRIPT, "退潮前后"),
                "重启后分镜关联丢失");
        check(ok(project.runtime().queries().summary(query(), shotTab.shotController().state()
                .rows().stream().filter(r -> SHOT_A.equals(r.name())).findFirst().orElseThrow().assetId())).name()
                .equals(SHOT_A), "分镜资产缺失");
        shot("restart");
        System.out.println("9 PASS 退出并重启正式应用，重新打开项目后资产、剧本与分镜可重新打开且内容一致");
        check(close(desktop, project), "重启后项目窗口无法关闭");
        stop();
        System.out.println("PHASE2 PASS");
    }

    public static void main(String[] args) throws Exception {
        var out = Path.of(args[0]);
        var mode = args.length > 1 ? args[1] : "phase1";
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            var probe = new EditorD5D6Probe(out);
            if (mode.equals("phase1")) probe.phase1();
            else probe.phase2();
        } finally {
            Platform.exit();
        }
    }
}
