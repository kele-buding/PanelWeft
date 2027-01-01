package org.panelweft.app;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Tab;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import org.panelweft.api.*;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.runtime.JavaFxScheduler;
import org.panelweft.editor.service.ShotEditorController;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.EditorText;
import org.panelweft.editor.ui.ReferencePickerPane;
import org.panelweft.editor.ui.ShotEditorPane;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Typography;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/**
 * Desktop acceptance for PR 33. Uses the production launcher and editor controls in a
 * new SQLite sample project. External edits use the same project's real Core services.
 */
public final class ShotRevisionProbe {
    private final LifecycleProbe windows;
    private Desktop.ProjectWindow project;
    private ProjectRuntime runtime;
    private Session session;
    private EditTab live;

    private ShotRevisionProbe(Path out) throws Exception {
        windows = new LifecycleProbe(out);
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            new ShotRevisionProbe(Path.of(args[0])).run();
        } finally {
            Platform.exit();
        }
    }

    private void launch() throws Exception {
        windows.start();
        click(windows.launcher(), "#sample-project");
        until(() -> owned(windows.launcher()) != null);
        var dialog = fx(() -> owned(windows.launcher()));
        input(dialog, "sample-parent", windows.root().toString());
        until(() -> !node(dialog, "#sample-submit").isDisabled());
        click(dialog, "#sample-submit");
        until(() -> windows.desktop().windows().size() == 1);
        project = fx(() -> windows.desktop().windows().getFirst());
        runtime = project.runtime();
        session = project.context().session();
        until(() -> active(project) instanceof OverviewTab);
        size(project.stage(), 1280, 800);
    }

    private Query query() { return new Query(session, randomUUID()); }
    private Order order() { return ok(runtime.structures().order(query(), OrderKind.SHOTS)); }
    private Ref current(AssetId id) { return ok(runtime.queries().summary(query(), id)).current(); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }

    private Order externalSave(List<AssetId> ids, AssetEdit edit) {
        var members = new ArrayList<ShotMember>();
        for (var id : ids) {
            var base = current(id);
            members.add(new ShotMember(new DraftId(randomUUID()), base, null,
                    edit != null && base.equals(edit.base()) ? edit : null));
        }
        var write = new Write(session, new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 1), null);
        var receipt = ok(runtime.structures().saveShots(write,
                new ShotOrder(order().revision(), members, List.of(), null)));
        ok(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));
        var result = order();
        check(result.members().equals(ids) && receipt.structureRevision() == result.revision(), "外部编排未生效");
        return result;
    }

    private EditTab open(Ref ref) throws Exception {
        ok(fx(() -> project.host().open(EvidenceViews.at(View.EDIT, session, ref))));
        until(() -> active(project) instanceof EditTab tab && tab.ready() && ref.equals(tab.baseRef())
                && tab.shotController() != null && tab.shotController().state().selectedRow().detailLoaded()
                && nameField(content()) != null);
        return fx(() -> (EditTab) active(project));
    }

    private void select(EditTab tab) throws Exception {
        change(() -> {
            var tabs = project.host().tabs();
            tabs.getSelectionModel().select(tabs.getTabs().stream()
                    .filter(t -> t.getUserData() == tab).findFirst().orElseThrow());
        });
        until(() -> active(project) == tab);
    }

    private Node content() { return active(project).content(); }
    private static TextField nameField(Node root) {
        return root.lookupAll(".text-field").stream()
                .filter(n -> n instanceof TextField f && "分镜名称".equals(f.getPromptText()))
                .map(TextField.class::cast).findFirst().orElse(null);
    }

    private static List<TextArea> fields(Node root) {
        return root.lookupAll(".text-area").stream().map(TextArea.class::cast).toList();
    }

    private ListView<?> list(String placeholder) {
        return content().lookupAll(".list-view").stream()
                .filter(n -> n instanceof ListView<?> list && list.getPlaceholder() instanceof Label label
                        && label.getText().startsWith(placeholder))
                .map(ListView.class::cast).findFirst().orElseThrow();
    }

    private static Button button(Node root, String text) {
        return root.lookupAll(".button").stream()
                .filter(n -> n instanceof Button b && text.equals(b.getText()) && b.isVisible())
                .map(Button.class::cast).findFirst().orElse(null);
    }

    private void press(String text) throws Exception {
        until(() -> button(content(), text) != null && !button(content(), text).isDisabled());
        change(() -> {
            var b = button(content(), text);
            check(b != null && !b.isDisabled(), "不可点击 " + text);
            b.fire();
        });
    }

    private static void verifyControls(Node root, boolean editable) {
        var inputs = new ArrayList<TextInputControl>(fields(root));
        inputs.add(nameField(root));
        check(inputs.size() == 4 && inputs.stream().allMatch(t -> (t.isEditable() && !t.isDisabled()) == editable),
                "分镜名称、描述、动作、对白的编辑状态错误");
        for (String action : List.of("关联脚本…", "添加角色引用…", "添加场景引用…", "添加道具引用…", "添加素材引用…")) {
            var b = button(root, action);
            check(b != null && b.isDisabled() != editable, action + "启用状态错误");
        }
        if (!editable) {
            check(button(root, "移除/恢复所选引用").isDisabled() && button(root, "清除脚本关联").isDisabled(),
                    "只读状态仍可移除引用");
        }
    }

    private void verifyDetail(EditTab tab, Detail expected, boolean editable) throws Exception {
        change(() -> {
            var row = tab.shotController().state().selectedRow();
            check(active(project) == tab && row != null && row.detailLoaded() && row.base().equals(expected.info().ref())
                    && row.equals(list("尚无分镜").getSelectionModel().getSelectedItem()), "选择与详情不一致");
            check(row.content().equals(expected.content()) && row.name().equals(expected.name())
                    && row.baseLinkRevision() == expected.linkRevision() && row.links().equals(expected.effective()),
                    "正文或引用与正式版本不一致");
            verifyControls(content(), editable);
            var areas = fields(content());
            check(nameField(content()).getText().equals(row.name()) && areas.get(0).getText().equals(row.description())
                    && areas.get(1).getText().equals(row.action()) && areas.get(2).getText().equals(row.dialogue()),
                    "分镜文本框与编辑模型不一致");
            String script = "脚本 @ " + EditorText.shortId(row.scriptRef().version().value());
            check(list("尚无引用").getItems().equals(row.references()) && content().lookupAll(".label").stream()
                    .anyMatch(n -> n instanceof Label label && script.equals(label.getText())), "引用列表或脚本显示错误");
        });
    }

    private void verifyOrder(Order expected) throws Exception {
        until(() -> {
            var state = live.shotController().state();
            return !state.filterActive() && state.orderRevision() == expected.revision()
                    && state.selectedRow() != null && state.selectedRow().detailLoaded();
        });
        change(() -> {
            var rows = live.shotController().state().rows();
            check(expected.members().equals(rows.stream().map(ShotRow::assetId).toList())
                    && list("尚无分镜").getItems().equals(rows), "正式编排、控制器、列表不一致");
        });
    }

    private void dialogue(String text) throws Exception {
        change(() -> {
            verifyControls(content(), true);
            fields(content()).get(2).setText(text);
            check(live.dirty() && live.shotController().state().selectedRow().dialogue().equals(text)
                    && fields(content()).get(2).getText().equals(text), "对白输入未进入编辑器或没有未保存保护");
        });
    }

    private Detail saveDialogue(Detail before, String dialogue, List<AssetId> expectedOrder) throws Exception {
        dialogue(dialogue);
        press("保存");
        until(() -> !live.leaveBlocked() && !live.dirty() && !before.info().ref().equals(live.baseRef()));
        var saved = detail(current(before.info().ref().asset()));
        var text = (TextContent) before.content();
        check(saved.info().versionNumber() == before.info().versionNumber() + 1
                && saved.name().equals(before.name()) && saved.effective().equals(before.effective())
                && saved.content().equals(new TextContent(text.text(), text.action(), dialogue)), "正式版本写回了旧内容");
        var order = order();
        check(order.members().equals(expectedOrder), "保存对白回退了正式编排");
        verifyOrder(order);
        verifyDetail(live, saved, true);
        return saved;
    }

    private void closeUnchanged(Detail saved) throws Exception {
        var before = order();
        dialogue("即将撤回的临时对白");
        dialogue(((TextContent) saved.content()).dialogue());
        change(() -> Event.fireEvent(project.host().tabs().getSelectionModel().getSelectedItem(),
                new Event(Tab.TAB_CLOSE_REQUEST_EVENT)));
        until(() -> owned(project.stage()) != null);
        change(() -> {
            var save = button(owned(project.stage()).getScene().getRoot(), "保存");
            check(save != null && !save.isDisabled(), "离开对话框不能保存");
            save.fire();
        });
        until(() -> project.host().tabs().getTabs().stream().noneMatch(t -> t.getUserData() == live));
        check(order().equals(before) && current(saved.info().ref().asset()).equals(saved.info().ref()),
                "无变化保存增加了版本或更改了编排");
    }

    /** Only this auxiliary pane injects a lost reply, after Core actually read the requested version. */
    private void retryLostDetail(Detail original) throws Exception {
        var ref = original.info().ref();
        var gate = new PageQueryGate(runtime.queries(), ref::equals);
        var pane = fx(() -> {
            var view = new AtomicReference<ShotEditorPane>();
            var controller = ShotEditorController.open(session, ref, gate, runtime.structures(), runtime.commands(),
                    runtime.drafts(), runtime.projects(), new JavaFxScheduler(), () -> true, () -> view.get().refresh());
            view.set(new ShotEditorPane(controller, project.host(), null));
            return view.get();
        });
        try {
            until(gate.received::isDone);
            change(() -> {
                verifyControls(pane, false);
                check(fields(pane).stream().allMatch(TextArea::isDisabled) && nameField(pane).isDisabled(),
                        "尚未就绪的正文输入框未禁用");
            });
            gate.interruptDelivery();
            until(() -> pane.lookupAll(".label").stream().anyMatch(n -> n instanceof Label l && l.isVisible()
                    && l.getText().contains("分镜详情读取失败")));
            change(() -> {
                verifyControls(pane, false);
                check(!pane.controller().state().selectedRow().detailLoaded() && button(pane, "重试详情") != null
                        && !button(pane, "重试详情").isDisabled(), "详情读取失败后缺少重试入口");
                // A pending control event can still arrive after the field was disabled.
                fields(pane).get(2).setText("应拒绝的输入");
            });
            until(() -> fields(pane).get(2).getText().equals(pane.controller().state().selectedRow().dialogue()));
            change(() -> {
                check(!pane.controller().dirty() && !"应拒绝的输入".equals(fields(pane).get(2).getText()),
                        "详情失败后接受了输入或显示了未记录的文本");
                button(pane, "重试详情").fire();
            });
            until(() -> pane.controller().state().selectedRow().detailLoaded());
            change(() -> {
                var row = pane.controller().state().selectedRow();
                verifyControls(pane, true);
                check(ref.equals(row.base()) && original.content().equals(row.content())
                        && original.effective().equals(row.links()) && button(pane, "重试详情") == null,
                        "重试没有恢复原始分镜");
                fields(pane).get(2).setText("重试后编辑");
                check(pane.controller().dirty() && "重试后编辑".equals(pane.controller().state().selectedRow().dialogue()),
                        "重试后输入没有被记录");
            });
        } finally {
            gate.release();
            change(pane.controller()::close);
        }
        System.out.println("PASS A33-01 独立面板在真实读取后中断一次回调，失败禁编且可重试恢复");
    }

    private void run() throws Exception {
        launch();
        var ids = order().members();
        var first = ids.get(0);
        var second = ids.get(1);
        var third = ids.get(2);
        var v1 = detail(current(first));
        check("远眺".equals(v1.name()) && v1.info().versionNumber() == 1, "样例分镜不符");
        live = open(v1.info().ref());
        verifyDetail(live, v1, true);
        press("添加角色引用…");
        until(() -> content().lookupAll("*").stream().anyMatch(ReferencePickerPane.class::isInstance));
        // JavaFxScheduler delivers detail callbacks on a later FX turn.
        change(() -> {
            var selection = list("尚无分镜").getSelectionModel();
            selection.select(1);
            var loading = live.shotController().state().selectedRow();
            check(second.equals(loading.assetId()) && !loading.detailLoaded(), "未进入详情读取阶段");
            verifyControls(content(), false);
            check(content().lookupAll("*").stream().noneMatch(ReferencePickerPane.class::isInstance),
                    "切换分镜后仍保留上一行的引用选择器");
            selection.select(0);
        });
        until(() -> v1.info().ref().equals(live.baseRef())
                && live.shotController().state().selectedRow().detailLoaded());
        var moved = externalSave(List.of(second, first, third), null);
        verifyOrder(moved);
        verifyDetail(live, v1, true);
        closeUnchanged(v1);
        System.out.println("PASS A33-01 详情读取期间禁编，自动刷新后保留选择、正文及引用并可直接编辑");

        live = open(v1.info().ref());
        var newScript = text(runtime, session, Kind.SCRIPT, null, "暮色来信", "潮水涨起。");
        var scene = detail(current(second)).effective().stream().filter(l -> l.use() == Use.SCENE).findFirst().orElseThrow();
        var links = List.of(new Link(newScript, Use.SCRIPT, "新剧本", "续篇", null, null), scene);
        var revision = new AssetEdit(Kind.SHOT, v1.info().ref(), v1.linkRevision(), "远眺归帆",
                new TextContent("岸边远景", "挥手", "船来了"), links, null, null, null);
        press("按所选脚本筛选");
        until(() -> live.shotController().state().filterMatch() != null);
        change(() -> verifyControls(content(), false));
        var filtered = externalSave(List.of(first, third, second), null);
        until(() -> live.shotController().state().filterProblem() != null);
        press("重试筛选");
        until(() -> {
            var match = live.shotController().state().filterMatch();
            return match != null && match.orderRevision() == filtered.revision();
        });
        change(() -> {
            var state = live.shotController().state();
            verifyControls(content(), false);
            check(state.filterActive() && filtered.members().equals(state.filterMatch().matches())
                    && list("尚无分镜").getItems().equals(state.visibleRows()) && button(content(), "保存") == null,
                    "重试筛选没有按最新全序只读显示");
        });
        check(order().equals(filtered) && current(first).equals(v1.info().ref()), "重试筛选意外写入");
        var external = externalSave(List.of(third, first, second), revision);
        var v2 = detail(current(first));
        check(v2.info().versionNumber() == 2 && v2.effective().equals(links), "外部 V2 引用不符");
        until(() -> live.shotController().state().filterProblem() != null);
        press("返回全序并重读");
        verifyOrder(external);
        verifyDetail(live, v2, true);
        check(order().equals(external) && current(first).equals(v2.info().ref()), "重读意外写入");
        var v3 = saveDialogue(v2, "看见灯塔了", external.members());
        System.out.println("PASS A33-02/03 返回全序后按 V2 正文、脚本、引用和外部顺序只改对白，回查 V3");

        var history = open(v1.info().ref());
        verifyDetail(history, v1, false);
        select(live);
        press("下移");
        var drafts = fx(() -> live.shotController().orderDrafts());
        var sequence = fx(drafts::sequence);
        check(sequence > 0, "调序没有推进草稿序号");
        until(() -> drafts.lastAckedSequence() == sequence);
        var stored = ok(runtime.drafts().read(query(), drafts.draftId())).orElseThrow();
        var reordered = List.of(third, second, first);
        check(stored.head().sequence() == sequence && stored.edit() instanceof ShotOrder snapshot
                && snapshot.members().stream().map(m -> m.base().asset()).toList().equals(reordered),
                "整单草稿未按当前顺序暂存");
        var v4 = saveDialogue(v3, "等你靠岸", reordered);
        check(fx(drafts::sequence) > sequence, "整单草稿仍沿用调序时的序号");
        select(history);
        verifyDetail(history, v1, false);
        check(fx(() -> history.isReadOnly() && !history.enabled().contains(TabAction.SAVE)
                && history.location().exact().equals(v1.info().ref())), "历史 V1 已切换或可保存");
        System.out.println("PASS A33-05/01 调序暂存可读后修改一条并保存 V4，历史仍固定 V1 且只读");

        select(live);
        closeUnchanged(v4);
        System.out.println("PASS A33-06 改回原文后选择保存，标签关闭且无新版本");
        retryLostDetail(v4);
        check(close(windows.desktop(), project), "项目窗口关闭失败");
        windows.stop();
    }
}
