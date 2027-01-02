package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.app.Desktop.ProjectWindow;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Real launcher, per-project workbenches and SQLite. Never open an existing user project. */
public final class EditorWorkbenchProbe {
    private final Path out;
    private final LifecycleProbe windows;
    private final Desktop desktop;
    private ProjectWindow project;
    private static final String V3 = "林遥将菱形袖章缝紧，把信装入防潮袋。";
    private static final String NEXT = V3 + "她又折回灯塔，带上了铜铃。";

    private EditorWorkbenchProbe(Path out, LifecycleProbe windows) {
        this.out = out;
        this.windows = windows;
        this.desktop = windows.desktop();
    }

    private static TreeCell<?> roleCell(ProjectWindow window) {
        var tree = (TreeView<?>) node(window.stage(), "#asset-tree");
        return tree.isDisabled() ? null : tree.lookupAll(".tree-cell").stream()
                .filter(n -> n instanceof TreeCell<?> cell && !cell.isEmpty()
                        && cell.lookup(".tree-asset") instanceof Label name && name.getText().equals("林遥"))
                .map(TreeCell.class::cast).findFirst().orElse(null);
    }

    private static EditTab role(ProjectWindow window) throws Exception {
        input(window.stage(), "asset-search", "林遥");
        until(() -> roleCell(window) != null);
        change(() -> roleCell(window).fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5,
                MouseButton.PRIMARY, 2, false, false, false, false, false, false, false, false, false, true, null)));
        until(() -> active(window) instanceof EditTab edit && edit.ready() && !edit.isReadOnly() && edit.baseRef() != null && body(edit) != null);
        return fx(() -> (EditTab) active(window));
    }

    private static TextArea body(EditTab editor) { return (TextArea) editor.content().lookup(".text-area"); }

    private static Button button(Node root, String text) {
        return root.lookupAll(".button").stream().filter(n -> n instanceof Button b && text.equals(b.getText())
                && b.isVisible() && !b.isDisabled()).map(Button.class::cast).findFirst()
                .orElseThrow(() -> new AssertionError("Missing command " + text));
    }

    private static Button overviewItem(ProjectWindow window, String text) {
        return active(window).content().lookupAll(".overview-item").stream()
                .filter(n -> n instanceof Button b && b.getAccessibleText().contains(text) && !b.isDisabled())
                .map(Button.class::cast).findFirst().orElse(null);
    }

    private static void answer(ProjectWindow window, String text) throws Exception {
        until(() -> owned(window.stage()) != null);
        change(() -> button(owned(window.stage()).getScene().getRoot(), text).fire());
    }

    private static void closeTab(ProjectWindow window) {
        var tab = window.host().tabs().getSelectionModel().getSelectedItem();
        Event.fireEvent(tab, new Event(Tab.TAB_CLOSE_REQUEST_EVENT));
    }

    private static long edits(ProjectWindow window) {
        return window.host().tabs().getTabs().stream().filter(tab -> tab.getUserData() instanceof EditTab).count();
    }

    private void sample() throws Exception {
        var launcher = windows.launcher();
        click(launcher, "#sample-project");
        until(() -> owned(launcher) != null);
        var dialog = fx(() -> owned(launcher));
        input(dialog, "sample-parent", windows.root().toString());
        until(() -> !node(dialog, "#sample-submit").isDisabled()
                && ((Label) node(dialog, "#sample-directory")).getText().startsWith(windows.root().toString()));
        click(dialog, "#sample-submit");
        until(() -> desktop.windows().size() == 1);
        project = fx(() -> desktop.windows().getFirst());
        pictures(project.stage());
        size(project.stage(), 1280, 800);
        check(fx(() -> selected(project.stage(), "library") && project.host().registered(View.EDIT)
                && project.host().registered(View.LIBRARY) && project.host().registered(View.GENERATE)
                && project.host().registered(View.PAGE)
                && project.stage().getScene().lookup("#nav-projects") == null), "Module assembly");
    }

    private static void dimensions(EditTab edit) {
        var area = body(edit);
        var save = button(edit.content(), "保存");
        check(area.getWidth() > 180 && area.getHeight() >= 60 && save.getWidth() >= save.prefWidth(-1) - 1,
                "Missing writing area or clipped save command");
    }

    private void editAndSave() throws Exception {
        var stage = project.stage();
        var host = project.host();
        var session = project.context().session();
        var runtime = project.runtime();
        var editor = role(project);
        var before = fx(editor::baseRef);
        check(ok(runtime.queries().summary(query(project), before.asset())).versionCount() == 2, "Unexpected base");
        change(() -> body(editor).setText(V3));
        click(stage, "#nav-graph");
        click(stage, "#project-home");
        until(() -> active(project) instanceof OverviewTab && overviewItem(project, "林遥") != null);
        change(() -> overviewItem(project, "林遥").fire());
        until(() -> active(project) == editor);
        check(fx(() -> V3.equals(body(editor).getText()) && editor.dirty()), "Switching lost input");
        click(stage, "#nav-library");
        for (var size : new int[][]{{1280, 800}, {1024, 768}, {865, 592}, {1440, 900}}) {
            size(stage, size[0], size[1]);
            if (fx(() -> stage.getScene().getHeight() != size[1] || stage.getScene().getWidth() != size[0])) {
                System.out.println("NOT RUN native editor " + size[0] + "x" + size[1]);
                WorkbenchProbe.liveRoot(project, out, size[0], size[1], "-editor", () -> dimensions(editor));
            } else {
                change(() -> dimensions(editor));
                windows.pair(stage, "editor-" + size[0]);
            }
        }
        size(stage, 1280, 800);
        change(() -> {
            button(editor.content(), "保存").fire();
            check(editor.controller().saving(), "Write was not started");
            body(editor).setText(NEXT);
        });
        until(() -> !editor.leaveBlocked() && !before.equals(editor.baseRef()));
        var saved = fx(editor::baseRef);
        var detail = ok(runtime.queries().detail(query(project), saved));
        check(detail.info().versionNumber() == 3 && ((TextContent) detail.content()).text().equals(V3), "V3 content");
        check(fx(() -> NEXT.equals(body(editor).getText()) && editor.dirty()), "Late save overwrote newer input");
        until(() -> roleCell(project) != null && roleCell(project).getTooltip().getText().contains("V3"));
        var issues = ok(runtime.dependencies().impacts(new Window(query(project), 0, 100, null), null));
        check(issues.items().stream().flatMap(i -> i.causes().stream()).anyMatch(i -> saved.equals(i.target())),
                "No impact for V3");
        windows.pair(stage, "saved-new-input");
        change(() -> openMenu(roleCell(project), "查看版本历史"));
        until(() -> active(project) instanceof HistoryTab h && saved.equals(h.resumeAt().exact())
                && ((TableView<?>) h.content().lookup("#history-versions")).getItems().size() == 3);
        windows.pair(stage, "history");
        change(() -> button(active(project).content(), "打开所选版本").fire());
        until(() -> active(project) == editor);
        System.out.println("A/G sample, real settings, V2 -> V3, newer input, tree, history and impact passed");
        click(stage, "#project-home");
        until(() -> active(project) instanceof OverviewTab && overviewItem(project, "林遥  V3") != null);
        windows.pair(stage, "overview");
        change(() -> overviewItem(project, "林遥  V3").fire());
        until(() -> active(project) == editor);
        click(stage, "#project-home");
        until(() -> active(project) instanceof OverviewTab);
        check(role(project) == editor, "Tree created another writable editor");
        change(() -> openMenu(roleCell(project), "查看依赖图"));
        until(() -> active(project) instanceof GraphTab g && g.ready() && saved.equals(g.exact));
        change(() -> {
            var graph = (GraphTab) active(project);
            var point = graph.geometry.positions().get(saved);
            graph.canvas.click(graph.canvas.screenX(point.centerX()), graph.canvas.screenY(point.centerY()), true);
        });
        until(() -> active(project) == editor);
        change(() -> openMenu(roleCell(project), "依赖追溯"));
        until(() -> active(project) instanceof TraceTab t && saved.equals(t.exact));
        click(stage, "#trace-asset");
        until(() -> active(project) == editor);
        check(fx(() -> edits(project) == 1 && body(editor).getText().equals(NEXT)), "Mixed routes replaced draft");
        ok(fx(() -> host.open(EvidenceViews.at(View.EDIT, session, before))));
        until(() -> active(project) instanceof EditTab e && e.ready() && e.isReadOnly() && before.equals(e.baseRef())
                && e.enabled().isEmpty() && body(e) != null && !body(e).isEditable());
        windows.pair(stage, "historical-readonly");
        var first = ok(runtime.queries().versions(new Window(query(project), 0, 10, null),
                before.asset(), Purpose.MANAGE)).items().stream().filter(v -> v.versionNumber() == 1).findFirst().orElseThrow();
        ok(fx(() -> host.open(EvidenceViews.at(View.EDIT, session, first.ref()))));
        until(() -> active(project) instanceof EditTab e && e.isReadOnly() && first.ref().equals(e.baseRef()));
        check(role(project) == editor && fx(() -> edits(project) == 3 && body(editor).getText().equals(NEXT)),
                "Two pinned versions must not alias V3");
        System.out.println("B same writable editor via tree, overview, history, graph and trace. Pinned V1/V2 passed");
        change(() -> closeTab(project));
        until(() -> owned(stage) != null);
        windows.pair(fx(() -> owned(stage)), "close");
        answer(project, "取消");
        until(() -> host.tabs().getSelectionModel().getSelectedItem().isClosable());
        var cancel = fx(() -> desktop.requestClose(project));
        answer(project, "取消");
        check(!cancel.toCompletableFuture().get(8, TimeUnit.SECONDS)
                && fx(() -> active(project) == editor && body(editor).getText().equals(NEXT)), "Cancel lost editor");
        var draft = fx(editor::draftId);
        var closing = fx(() -> desktop.requestClose(project));
        answer(project, "暂存草稿");
        check(closing.toCompletableFuture().get(8, TimeUnit.SECONDS), "Keep draft and close");
        var previous = project;
        ok(fx(() -> desktop.open(previous.id(), previous.context().project().directory())));
        project = fx(() -> desktop.windows().getFirst());
        check(!session.equals(project.context().session()), "Stale session");
        var stored = ok(project.runtime().drafts().read(query(project), draft)).orElseThrow();
        check(saved.equals(stored.head().base()), "Newer draft not rebound to V3");
        click(project.stage(), "#project-home");
        until(() -> {
            if (!(active(project) instanceof OverviewTab)) return false;
            var recover = overviewItem(project, "恢复草稿");
            if (recover == null) return false;
            recover.fire();
            return true;
        });
        until(() -> active(project) instanceof EditTab e && e.ready() && draft.equals(e.draftId()) && e.dirty() && body(e) != null);
        var restored = fx(() -> (EditTab) active(project));
        check(fx(() -> body(restored).getText().equals(NEXT)), "Wrong restored draft");
        windows.pair(project.stage(), "restored");
        System.out.println("C cancelled tab and window close, flushed draft, new session recovery passed");
        isolate(restored);
    }

    private void isolate(EditTab restored) throws Exception {
        var a = project;
        var first = a.context().project().directory();
        click(a.stage(), "#project-home");
        until(() -> active(a) instanceof OverviewTab);
        var clean = role(a);
        var old = fx(clean::baseRef);
        check(clean != restored && old.equals(fx(restored::baseRef)), "A draft must not consume the clean editor");
        ok(fx(() -> a.host().open(restored.location())));
        check(fx(() -> active(a) == restored), "Failed to return to restored draft");
        ok(fx(() -> desktop.sample(windows.root())));
        var b = fx(() -> desktop.windows().getLast());
        var other = role(b);
        var base = fx(other::baseRef);
        change(() -> body(other).setText("另一项目的林遥在岸边等候。"));
        var draft = fx(other::draftId);
        until(() -> other.controller().drafts().lastAckedSequence() == other.sequence());
        var previous = ok(b.runtime().drafts().read(query(b), draft)).orElseThrow();
        var tabs = fx(() -> List.copyOf(b.host().tabs().getTabs()));
        ok(fx(() -> desktop.open(a.id(), first)));
        check(fx(() -> desktop.windows().size() == 2 && desktop.windows().contains(a)), "Reopened live project");
        change(() -> button(restored.content(), "保存").fire());
        until(() -> !restored.dirty() && restored.location().asset() != null);
        var now = fx(restored::baseRef);
        check(ok(a.runtime().queries().detail(query(a), now)).info().versionNumber() == 4
                && ok(b.runtime().drafts().read(query(b), draft)).orElseThrow().equals(previous)
                && ok(b.runtime().queries().summary(query(b), base.asset())).current().equals(base)
                && fx(() -> active(b) == other && other.dirty() && tabs.equals(b.host().tabs().getTabs())),
                "Session isolation");
        ok(fx(() -> a.host().open(EvidenceViews.at(View.EDIT, a.context().session(), now))));
        until(() -> clean.isReadOnly() && old.equals(clean.baseRef()) && !body(clean).isEditable());
        check(fx(() -> active(a) == restored && edits(a) == 2), "Post-binding duplicate");
        click(a.stage(), "#project-home");
        until(() -> active(a) instanceof OverviewTab);
        check(role(a) == restored, "Tree followed a competing editor after draft binding");
        windows.pair(a.stage(), "window-a");
        windows.pair(b.stage(), "window-b");
        var closeOther = fx(() -> desktop.requestClose(b));
        answer(b, "保存");
        check(closeOther.toCompletableFuture().get(8, TimeUnit.SECONDS), "Save and close");
        check(close(desktop, a), "Close project A");
        System.out.println("F independent assets, dirty text, drafts, tabs, duplicate activation, save on close passed");
    }

    // Same failure fixture as ProjectRuntimeTest.j04. Only the probe's closed disposable copy
    // is faulted. Acceptance, lookup, reconciliation and UI delivery all use production services.
    private void interrupted() throws Exception {
        var directory = project.context().project().directory();
        check(directory.startsWith(windows.root()), "Expected temporary project");
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("panelweft.sqlite").toUri());
             var statement = db.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER lost_terminal BEFORE UPDATE OF status ON operation
                    WHEN NEW.status='CHECK' BEGIN SELECT RAISE(ABORT,'test'); END""");
        }
        ok(fx(() -> desktop.open(project.id(), directory)));
        project = fx(() -> desktop.windows().getFirst());
        change(project.host()::showLibrary);
        change(() -> project.host().panes().tools.lookupAll(".menu-button").stream()
                .filter(n -> n instanceof MenuButton m && m.getText().equals("新建")).map(MenuButton.class::cast)
                .findFirst().orElseThrow().getItems().stream().filter(i -> i.getText().equals("新建角色"))
                .findFirst().orElseThrow().fire());
        until(() -> active(project) instanceof EditTab e && e.ready() && e.controller() != null && body(e) != null);
        var edit = fx(() -> (EditTab) active(project));
        change(() -> {
            edit.controller().onNameChanged("林遥");
            body(edit).setText("应答中断后必须保留的角色设定");
            button(edit.content(), "保存").fire();
        });
        until(() -> edit.controller().hasPendingUnknown());
        windows.pair(project.stage(), "unresolved");
        var runtime = project.runtime();
        var pending = ok(runtime.pending(runtime.session()));
        check(pending.size() == 1 && pending.getFirst().status() == Status.UNKNOWN && !close(desktop, project),
                "Unresolved operation must block closing");
        var original = pending.getFirst().key();
        change(() -> button(edit.content(), "核对原操作").fire());
        until(() -> edit.controller().hasPendingUnknown());
        check(ok(runtime.pending(runtime.session())).getFirst().key().equals(original), "Replayed unknown write");
        change(project.host()::checkPending);
        until(() -> !project.host().root().isDisabled() && project.host().acceptingWork()
                && project.host().root().lookup(".pending-inbox") != null);
        for (int i = 0; i < 100; i++) {
            if (ok(runtime.commands().receipt(query(project), original)).outcome().status() == Status.FAILED) break;
            Thread.sleep(50);
        }
        check(ok(runtime.commands().receipt(query(project), original)).outcome().status() == Status.FAILED,
                "Exclusive reconciliation not complete");
        change(() -> button(edit.content(), "核对原操作").fire());
        until(() -> !edit.leaveBlocked() && edit.controller().saveStatus() == SaveStatus.FAILED);
        check(fx(() -> edit.dirty() && body(edit).getText().contains("必须保留"))
                && ok(runtime.pending(runtime.session())).isEmpty(), "Wrong result delivery");
        until(() -> project.host().root().lookup(".pending-inbox").lookup(".pending-row") == null);
        windows.pair(project.stage(), "failed");
        change(() -> {
            edit.controller().onNameChanged("山茶");
            button(edit.content(), "保存").fire();
        });
        until(() -> !edit.dirty() && edit.baseRef() != null);
        check(ok(runtime.queries().summary(query(project), fx(edit::baseRef).asset())).versionCount() == 1,
                "Duplicate first save");
        check(close(desktop, project), "Failed to leave after recovery");
        System.out.println("G interrupted terminal transaction, original key, guarded close, failure, retained input and retry passed");
    }

    private void untouched() throws Exception {
        var launcher = windows.launcher();
        until(launcher::isShowing);
        click(launcher, "#new-project");
        until(() -> owned(launcher) != null);
        var dialog = fx(() -> owned(launcher));
        input(dialog, "project-parent", windows.root().toString());
        input(dialog, "project-name", "空白项目");
        click(dialog, "#create-submit");
        until(() -> desktop.windows().size() == 1);
        var empty = fx(() -> desktop.windows().getFirst());
        until(() -> active(empty) instanceof OverviewTab && active(empty).content().lookup("#overview-sample") != null);
        change(() -> button(active(empty).content(), "新建设定").fire());
        until(() -> node(empty.stage(), "#library-new") instanceof MenuButton menu && menu.isShowing());
        for (String label : List.of("新建场景", "新建道具")) {
            var previous = fx(() -> active(empty));
            change(() -> {
                var menu = (MenuButton) node(empty.stage(), "#library-new");
                menu.hide();
                menu.getItems().stream().filter(item -> label.equals(item.getText())).findFirst().orElseThrow().fire();
            });
            until(() -> active(empty) != previous && active(empty) instanceof EditTab e && e.ready() && e.controller() != null);
            var draft = fx(() -> ((EditTab) active(empty)).draftId());
            check(ok(empty.runtime().drafts().read(query(empty), draft)).orElseThrow().head().sequence() == 0, "Not empty");
            if (label.equals("新建场景")) {
                change(() -> closeTab(empty));
                until(() -> active(empty) == previous);
                check(ok(empty.runtime().drafts().read(query(empty), draft)).isEmpty(), "Empty tab draft retained");
            } else {
                check(close(desktop, empty), "Empty project close failed");
                ok(fx(() -> desktop.open(empty.id(), empty.context().project().directory())));
                var reopened = fx(() -> desktop.windows().getFirst());
                check(ok(reopened.runtime().drafts().read(query(reopened), draft)).isEmpty(), "Empty window draft retained");
                recoverDelivery(reopened);
            }
        }
        System.out.println("C empty overview, scene and prop creation, untouched draft cleanup before tab and project exit passed");
    }

    // Stop between the committed command and client delivery. A later draft is already durable.
    private void recoverDelivery(ProjectWindow window) throws Exception {
        var runtime = window.runtime();
        var session = window.context().session();
        var draft = new DraftId(UUID.randomUUID());
        var submitted = new DraftMark(draft, 8);
        var write = new Write(session, new OperationId(UUID.randomUUID()), null, submitted, null);
        var v1 = new AssetEdit(Kind.PROP, null, null, "灯笼", new TextContent("蓝色", "", ""),
                List.of(), null, null, null);
        var next = new AssetEdit(Kind.PROP, null, null, "灯笼", new TextContent("蓝色，缀有红穗", "", ""),
                List.of(), null, null, null);
        ok(runtime.drafts().put(session, new DraftMark(draft, 9), next));
        var receipt = ok(runtime.commands().save(write, v1));
        var saved = receipt.versions().getFirst().saved();
        check(ok(runtime.pending(runtime.session())).getFirst().key().equals(receipt.key()), "Missing original key");
        check(close(desktop, window), "Failed to close with a committed receipt");
        ok(fx(() -> desktop.open(window.id(), window.context().project().directory())));
        var reopened = fx(() -> desktop.windows().getFirst());
        var host = reopened.host();
        until(() -> host.root().lookupAll(".pending-row .button").stream().anyMatch(
                b -> b instanceof Button item && "打开草稿".equals(item.getText()) && !item.isDisabled()));
        change(() -> button(host.root().lookup(".pending-inbox"), "打开草稿").fire());
        until(() -> active(reopened) instanceof EditTab e && e.ready() && !e.leaveBlocked()
                && draft.equals(e.draftId()) && saved.equals(e.baseRef()) && e.dirty() && body(e) != null);
        var editor = fx(() -> (EditTab) active(reopened));
        var current = reopened.runtime();
        check(fx(() -> body(editor).getText().equals("蓝色，缀有红穗"))
                && ok(current.pending(current.session())).isEmpty()
                && ok(current.drafts().read(query(reopened), draft)).orElseThrow().head().base().equals(saved)
                && ok(current.queries().summary(query(reopened), saved.asset())).versionCount() == 1,
                "Lost newer input or replayed the original command");
        until(() -> host.root().lookup(".pending-inbox").lookup(".pending-row") == null);
        windows.pair(reopened.stage(), "rebound");
        var leave = fx(() -> desktop.requestClose(reopened));
        answer(reopened, "暂存草稿");
        check(leave.toCompletableFuture().get(8, TimeUnit.SECONDS), "Unable to retain rebound draft");
        System.out.println("G recovered undelivered save 8 after restart, rebound newer draft 9, one version, no replay");
    }

    public static void main(String[] args) throws Exception {
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        Files.createDirectories(Path.of(System.getProperty("user.home")));
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            windows.start();
            var probe = new EditorWorkbenchProbe(out, windows);
            probe.sample();
            probe.editAndSave();
            probe.interrupted();
            probe.untouched();
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}
