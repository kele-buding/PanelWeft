package org.panelweft.app;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import org.panelweft.api.*;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.service.HandEditController;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.HandEditPane;
import org.panelweft.generation.page.PageTab;
import org.panelweft.ui.*;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Additional real-window checks for positions, interrupted discards and MANUAL plan delivery. */
public final class Integration02EditorDesktop {
    private final LifecycleProbe windows;
    private Desktop.ProjectWindow window;
    private ProjectRuntime runtime;
    private Session session;

    private Integration02EditorDesktop(Path out) throws Exception {
        windows = new LifecycleProbe(out);
    }

    private void bind() throws Exception {
        window = fx(() -> windows.desktop().windows().getFirst());
        runtime = window.runtime();
        session = window.context().session();
        size(window.stage(), 1100, 700);
    }

    private void open(Location location) throws Exception {
        ok(fx(() -> window.host().open(location)));
    }

    private Query query() { return new Query(session, UUID.randomUUID()); }
    private WorkspaceTab tab() { return active(window); }
    private Node find(String selector) { return tab().content().lookup(selector); }
    private Ref current(AssetId id) { return ok(runtime.queries().summary(query(), id)).current(); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }

    private static Button button(Node root, String title) {
        return root.lookupAll(".button").stream().filter(node -> node instanceof Button b
                && title.equals(b.getText()) && b.isVisible() && !b.isDisabled())
                .map(Button.class::cast).findFirst().orElse(null);
    }

    private void press(String title) throws Exception {
        until(() -> button(tab().content(), title) != null);
        change(() -> button(tab().content(), title).fire());
    }

    private void decide(String choice) throws Exception {
        until(() -> owned(window.stage()) != null
                && button(owned(window.stage()).getScene().getRoot(), choice) != null);
        change(() -> button(owned(window.stage()).getScene().getRoot(), choice).fire());
    }

    private Location pin(Ref page, Position slot) {
        return new Location(View.PAGE, session, page.asset(), page, null, null, slot, null, null, null, null, null);
    }

    private void slots(Ref page) throws Exception {
        open(EvidenceViews.at(View.TRACE, session, page));
        until(() -> find("#trace-paths") instanceof TableView<?> table && !table.getItems().isEmpty());
        change(() -> {
            var rows = (TableView<?>) find("#trace-paths");
            int index = 0;
            for (var item : rows.getItems()) {
                var path = ((Trace) item).path();
                if (path.size() == 1 && "TOP".equals(path.getFirst().link().position())) {
                    rows.getSelectionModel().select(index);
                    return;
                }
                index++;
            }
            throw new AssertionError("Missing upper panel path");
        });
        until(() -> find("#locate-slot-top") != null);
        change(() -> ((Button) find("#locate-slot-top")).fire());
        until(() -> find("#page-outline-top") != null && find("#page-outline-top").isVisible());
        var same = fx(this::tab);
        check(fx(() -> same.location().equals(pin(page, Position.TOP)) && same.enabled().isEmpty()), "Top");
        open(pin(page, Position.BOTTOM));
        until(() -> find("#page-outline-bottom").isVisible() && !find("#page-outline-top").isVisible());
        check(fx(() -> tab() == same && tab().location().position() == Position.BOTTOM
                && ((Label) find("#page-slot-heading")).getText().contains("下格")), "Bottom");
        open(pin(page, Position.TOP));
        check(fx(() -> tab() == same && find("#page-outline-top").isVisible() && !same.dirty()), "Reactivation");
        var failed = fx(() -> window.host().open(pin(page, Position.FULL))).toCompletableFuture().get();
        check(failed.status() == Status.FAILED && failed.problem().message().contains("格位")
                && fx(() -> tab() == same && same.location().position() == Position.TOP), "Invalid position");
        System.out.println("PASS I01-P2-01 trace to exact page, upper/lower focus, reuse, invalid slot");
    }

    private PageTab page(Ref page) throws Exception {
        open(new Location(View.PAGE, session, page.asset(), null, null, null, null, null, null, null, null, null));
        until(() -> tab() instanceof PageTab && !find("#page-name").isDisabled());
        return (PageTab) fx(this::tab);
    }

    private static TextField name(PageTab page) { return (TextField) page.content().lookup("#page-name"); }

    private TextArea description() {
        return tab().content().lookupAll(".text-area").stream().filter(n -> n instanceof TextArea a
                && a.isEditable() && !a.isDisabled()).map(TextArea.class::cast).findFirst().orElse(null);
    }

    private void interrupted(Ref role, Ref stacked, Ref single) throws Exception {
        open(EvidenceViews.at(View.EDIT, session, role));
        until(() -> tab() instanceof EditTab edit && edit.ready() && description() != null);
        var edit = (EditTab) fx(this::tab);
        var original = fx(() -> description().getText());
        change(() -> description().setText("决定放弃的设定"));
        var first = page(stacked);
        change(() -> name(first).setText("决定放弃的页稿"));
        until(first::staged);
        var stored = fx(first::leaveMark);
        change(() -> name(first).setText("未保存的本地输入"));
        var local = fx(first::leaveMark);
        open(new Location(View.PAGE, session, stacked.asset(), stacked, null, stored.draft(),
                Position.BOTTOM, null, null, null, null, null));
        until(() -> find("#page-outline-bottom") != null && find("#page-outline-bottom").isVisible());
        check(fx(() -> tab() == first && local.equals(first.leaveMark()) && !local.equals(stored)
                && name(first).getText().equals("未保存的本地输入")), "Position must preserve local draft changes");
        var second = page(single);
        change(() -> name(second).setText("保留的第二页"));
        until(() -> first.staged() && second.staged() && edit.dirty());
        var mark = fx(first::leaveMark);
        // A new keystroke after consent must invalidate only the later discard.
        change(() -> name(first).disableProperty().addListener((p, before, disabled) -> {
            if (disabled) name(second).setText("确认后继续修改的第二页");
        }));
        var closing = fx(() -> windows.desktop().requestClose(window));
        decide("放弃修改");
        decide("放弃修改");
        decide("放弃修改");
        check(!closing.toCompletableFuture().get(15, TimeUnit.SECONDS), "Later revision must block close");
        until(() -> window.host().acceptingWork() && !window.host().root().isDisabled());
        check(fx(() -> first.discarded() && !first.acceptsLiveLink(stacked.asset())
                && !ViewRegistry.sameTab(first, first.location())
                && window.host().tabs().getTabs().stream().noneMatch(t -> t.getUserData() == first || t.getUserData() == edit)
                && second.dirty() && name(second).getText().equals("确认后继续修改的第二页")), "Discard isolation");
        check(ok(runtime.drafts().read(query(), mark.draft())).isEmpty(), "Discarded draft revived");
        var reopened = page(stacked);
        String savedName = detail(stacked).name();
        check(fx(() -> first != reopened && name(reopened).getText().equals(savedName)), "Reopen saved page");
        open(EvidenceViews.at(View.EDIT, session, role));
        until(() -> tab() instanceof EditTab next && next.ready() && description() != null);
        check(fx(() -> tab() != edit && description().getText().equals(original)), "Reopen saved role");
        var quit = fx(() -> windows.desktop().requestClose(window));
        decide("暂存草稿");
        check(quit.toCompletableFuture().get(15, TimeUnit.SECONDS), "Close after interruption");
        System.out.println("PASS I01-P2-02 interrupted close retired only confirmed page and asset, preserved later edits");
    }

    private void reopen() throws Exception {
        var old = window;
        ok(fx(() -> windows.desktop().open(old.id(), old.context().project().directory())));
        bind();
        check(!session.equals(old.context().session()), "New session expected");
    }

    private void step(UUID plan, UUID step) throws Exception {
        open(EvidenceViews.plan(session, plan, step));
        until(() -> atStep(step));
    }

    private boolean atStep(UUID step) {
        return tab() instanceof PlanTab p && step.equals(p.resumeAt().step())
                && find("#plan-steps") instanceof TableView<?> table
                && table.getSelectionModel().getSelectedItem() instanceof Step current
                && step.equals(current.spec().id());
    }

    private EditTab enter(PlanMode mode) throws Exception {
        press("前往编辑");
        until(() -> tab() instanceof EditTab e && e.ready() && e.handoff() != null
                && e.handoff().step() != null && e.handoff().mode() == mode);
        return (EditTab) fx(this::tab);
    }

    private HandEditController handEdit() throws Exception {
        until(() -> find(".scroll-pane") instanceof ScrollPane pane && pane.getContent() instanceof HandEditPane);
        return fx(() -> ((HandEditPane) ((ScrollPane) find(".scroll-pane")).getContent()).controller());
    }

    private void keepAndRestore(UUID plan, UUID step, Ref frame, DraftId draft) throws Exception {
        var independent = new Location(View.EDIT, session, frame.asset(), null, null, draft,
                null, null, null, null, null, null);
        var original = fx(this::tab);
        var duplicate = fx(() -> window.host().open(independent)).toCompletableFuture().get(10, TimeUnit.SECONDS);
        check(duplicate.status() == Status.FAILED && duplicate.problem().message().contains("持有")
                && fx(() -> tab() == original), "Live plan draft must have only one writer");
        var pending = ok(runtime.plans().get(query(), plan));
        var close = fx(() -> windows.desktop().requestClose(window));
        decide("暂存草稿");
        check(close.toCompletableFuture().get(15, TimeUnit.SECONDS), "Keep manual draft");
        reopen();
        var unproven = new Location(View.EDIT, session, frame.asset(), frame, null, draft,
                null, null, null, null, plan, step);
        var result = fx(() -> window.host().open(unproven)).toCompletableFuture().get(10, TimeUnit.SECONDS);
        check(result.status() == Status.FAILED && result.problem().message().contains("所属"),
                "A shared base does not prove step ownership");
        open(StartViews.overview(session));
        String selector = "#restore-draft-" + draft.value();
        until(() -> find(selector) instanceof Button b && !b.isDisabled());
        change(() -> ((Button) find(selector)).fire());
        until(() -> tab() instanceof EditTab e && e.ready() && draft.equals(e.draftId()));
        var independentHand = handEdit();
        check(fx(() -> tab().location().plan() == null && find("#independent-draft-note") != null
                && independentHand.canSave() && independentHand.base().equals(frame)
                && independentHand.state().prepared() == null && independentHand.state().contentResource() != null),
                "Independent draft restores the protected image");
        check(pending.equals(ok(runtime.plans().get(query(), plan))) && current(frame.asset()).equals(frame),
                "Draft recovery changed the plan or its target");
        System.out.println("PASS I02-08 kept frame draft, prevented duplicate writer, refused unproven binding, restored independently");
    }

    private void checkImpactSlot(Ref page, Ref frame) throws Exception {
        open(EvidenceViews.at(View.IMPACT, session, page));
        until(() -> find(".evidence-table") instanceof TableView<?> table && table.getItems().stream()
                .anyMatch(item -> item instanceof Issue issue && issue.actual().equals(frame)));
        change(() -> {
            var table = (TableView<?>) find(".evidence-table");
            for (int i = 0; i < table.getItems().size(); i++) {
                var issue = (Issue) table.getItems().get(i);
                if (issue.actual().equals(frame)) {
                    table.getSelectionModel().select(i);
                    return;
                }
            }
            throw new AssertionError("Missing frame change");
        });
        until(() -> find("#locate-slot-top") instanceof Button);
        change(() -> ((Button) find("#locate-slot-top")).fire());
        until(() -> tab() instanceof PageTab && find("#page-outline-top") != null
                && find("#page-outline-top").isVisible());
        check(fx(() -> tab().location().equals(pin(page, Position.TOP)) && !tab().dirty()), "Impact slot");
        System.out.println("PASS I01-P2-01 draft input retained, impact path to exact page and slot");
    }

    private void manual(Ref role, Ref frame, Ref page) throws Exception {
        // Prepare the extra MANUAL fixture through Core. Feedback and saves go through the real editors.
        var first = new StepSpec(UUID.randomUUID(), role, Work.MANUAL, List.of(), List.of());
        var links = detail(frame).effective();
        var inputs = links.stream().map(l -> role.asset().equals(l.input().asset())
                ? new Requirement(null, first.id()) : new Requirement(l.input(), null)).toList();
        var last = new StepSpec(UUID.randomUUID(), frame, Work.MANUAL, List.of(), inputs);
        var draft = ok(runtime.plans().preview(query(), List.of(first, last)));
        var receipt = ok(runtime.plans().create(new Write(session, new OperationId(UUID.randomUUID()),
                null, null, null), draft));
        ok(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));
        UUID plan = receipt.objects().getFirst();
        step(plan, first.id());
        var originalPlan = fx(this::tab);
        var editor = enter(PlanMode.LOCATED);
        check(fx(() -> editor.location().exact().equals(role) && editor.location().plan().equals(plan)
                && editor.location().step().equals(first.id())), "Manual editor identity");
        press("返回计划");
        until(() -> atStep(first.id()) && tab() == originalPlan);
        check(enter(PlanMode.LOCATED) == editor, "Manual editor should be reused");
        press("退出计划编辑");
        until(() -> editor.handoff().mode() == PlanMode.EXITED && editor.location().plan() == null);
        check(ok(runtime.plans().get(query(), plan)).ordered().getFirst().state() == StepState.READY,
                "Exiting must not start the plan");
        step(plan, first.id());
        var running = enter(PlanMode.LOCATED);
        check(running != editor, "An independent editor cannot take over the plan");
        press("开始执行");
        until(() -> running.handoff().mode() == PlanMode.ACTIVE && !running.leaveBlocked());
        var started = ok(runtime.plans().get(query(), plan));
        check(started.ordered().getFirst().state() == StepState.RUNNING
                && started.ordered().getLast().state() == StepState.WAITING, "Manual start");
        check(close(windows.desktop(), window), "Close running manual step");
        reopen();
        step(plan, first.id());
        var restoredPlan = fx(this::tab);
        var resumed = enter(PlanMode.BLOCKED);
        press("重读计划");
        until(() -> resumed.handoff().mode() == PlanMode.ACTIVE && description() != null);
        check(started.equals(ok(runtime.plans().get(query(), plan))), "Resume sent duplicate feedback");
        change(() -> description().setText("手动更新后的角色设定"));
        until(resumed::dirty);
        var cancel = fx(() -> windows.desktop().requestClose(window));
        decide("取消");
        check(!cancel.toCompletableFuture().get(15, TimeUnit.SECONDS) && current(role.asset()).equals(role),
                "Cancelled close must not save");
        until(() -> window.host().acceptingWork() && resumed.enabled().contains(TabAction.SAVE));
        press("保存");
        until(() -> !resumed.dirty() && !resumed.leaveBlocked());
        var updated = current(role.asset());
        var intermediate = ok(runtime.plans().get(query(), plan));
        check(updated.equals(intermediate.ordered().getFirst().result())
                && intermediate.ordered().getLast().state() == StepState.READY
                && ((TextContent) detail(updated).content()).text().equals("手动更新后的角色设定"), "Manual role save");
        press("返回计划");
        until(() -> atStep(first.id()) && tab() == restoredPlan);
        step(plan, last.id());
        var frameTab = enter(PlanMode.LOCATED);
        var hand = handEdit();
        check(fx(() -> frameTab.location().exact().equals(frame) && hand.state().inputs().stream()
                .anyMatch(l -> l.input().equals(updated)) && !hand.dirty() && !hand.canSave()), "Frame inputs");
        press("开始执行");
        until(() -> frameTab.handoff().mode() == PlanMode.ACTIVE);
        // Supply the result of the native file chooser. The normal prepare, save and receipt paths run unchanged.
        var file = windows.root().resolve("手修画格.png");
        var image = new java.awt.image.BufferedImage(96, 96, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 96; y++) for (int x = 0; x < 96; x++) image.setRGB(x, y, ((x * 2) << 16) + y * 2);
        check(javax.imageio.ImageIO.write(image, "png", file.toFile()), "Temporary artwork");
        ok(fx(() -> hand.chooseFile(file)));
        until(() -> hand.canSave() && hand.drafts().lastHead() != null);
        var draftId = fx(hand::draftId);
        keepAndRestore(plan, last.id(), frame, draftId);
        step(plan, last.id());
        var framePlan = fx(this::tab);
        var fresh = enter(PlanMode.BLOCKED);
        var replacement = handEdit();
        press("重读计划");
        until(() -> fresh.handoff().mode() == PlanMode.ACTIVE);
        check(fx(() -> !replacement.draftId().equals(draftId) && !replacement.dirty()
                && !replacement.canSave() && replacement.state().contentResource() == null),
                "Plan must not silently reuse an independent draft");
        ok(fx(() -> replacement.chooseFile(file)));
        until(replacement::canSave);
        press("保存");
        until(() -> !fresh.dirty() && !fresh.leaveBlocked());
        var output = current(frame.asset());
        var done = ok(runtime.plans().get(query(), plan));
        check(!output.equals(frame) && done.ordered().stream().allMatch(s -> s.state() == StepState.DONE)
                && done.ordered().getLast().result().equals(output) && detail(frame).effective().equals(links)
                && detail(output).effective().stream().anyMatch(l -> l.input().equals(updated)), "Manual frame save");
        press("返回计划");
        until(() -> atStep(last.id()) && tab() == framePlan);
        checkImpactSlot(page, frame);
        var quit = fx(() -> windows.desktop().requestClose(window));
        decide("放弃修改");
        check(quit.toCompletableFuture().get(15, TimeUnit.SECONDS), "Close manual project");
        System.out.println("PASS I02-08 exit, reopen running step, cancel, stepped role save, exact predecessor, hand-edited frame, return");
    }

    private void run() throws Exception {
        windows.start();
        try {
            ok(fx(() -> windows.desktop().sample(windows.root())));
            bind();
            var ids = ok(runtime.structures().order(query(), OrderKind.PAGES)).members();
            var stacked = current(ids.getFirst());
            var single = current(ids.getLast());
            var frame = ((PageLayout) detail(stacked).content()).slots().getFirst().frame();
            var role = current(detail(frame).effective().stream().filter(l -> l.use() == Use.CHARACTER)
                    .findFirst().orElseThrow().input().asset());
            slots(stacked);
            interrupted(role, stacked, single);
            reopen();
            manual(role, frame, stacked);
        } finally {
            windows.stop();
        }
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try { new Integration02EditorDesktop(Path.of(args[0])).run(); }
        finally { Platform.exit(); }
    }
}
