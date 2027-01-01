package org.panelweft.generation.workspace;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static java.util.concurrent.CompletableFuture.completedFuture;

abstract class StudioTab implements WorkspaceTab {
    final GenerationWorkspace studio;
    final Location at;
    final VBox body = new VBox(12);
    final ScrollPane scroll = new ScrollPane(body);
    final Label message = wrap("");
    final ToolBar actions = new ToolBar();
    final BorderPane root = new BorderPane(scroll);
    boolean closed;
    boolean busy;

    StudioTab(GenerationWorkspace studio, Location at) {
        this.studio = studio;
        this.at = at;
        body.setPadding(new Insets(16));
        body.setFillWidth(true);
        body.setMinWidth(0);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        message.setId("generation-status");
        var footer = new VBox(6, message, actions);
        footer.setPadding(new Insets(4, 12, 8, 12));
        root.setBottom(footer);
        root.setMinSize(0, 0);
        actions.setMinWidth(0);
    }

    static Label wrap(String text) {
        var value = new Label(text);
        value.setMinWidth(0);
        value.setMaxWidth(Double.MAX_VALUE);
        value.setMinHeight(Region.USE_PREF_SIZE);
        value.setWrapText(true);
        return value;
    }

    static TextArea read(String text, int lines) {
        var area = new TextArea(text);
        area.setWrapText(true);
        area.setEditable(false);
        area.setPrefRowCount(lines);
        area.setPrefColumnCount(10);
        area.setMinWidth(0);
        return area;
    }

    static TitledPane more(String title, Node child) {
        var pane = Ui.section(title, child);
        pane.setExpanded(false);
        return pane;
    }

    static String date(Instant when) {
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneId.systemDefault()).format(when);
    }

    static String caption(Detail item) {
        var info = item.info();
        return item.name() + " · V" + info.versionNumber()
                + (info.current().equals(info.ref()) ? "" : "（历史，现为 V" + info.currentVersionNumber() + "）")
                + (info.ability().selectable() || !info.ability().readable() ? "" : " · 已停用")
                + (info.ability().readable() && info.content() == Access.AVAILABLE ? "" : " · 资源不可读");
    }

    static String service(Endpoint endpoint) {
        return (endpoint.mode() == Mode.REAL ? "百炼 · " : "本地模拟 · ") + endpoint.model();
    }

    static String output(Parameters p) {
        return "单图 · " + (p.width() == null ? "默认尺寸" : p.width() + " × " + p.height())
                + (p.aspect() == null ? "" : " · " + p.aspect());
    }

    Button go(String title, Icon icon, Location target) {
        return Ui.button(title, icon, () -> show(studio.host.open(target), ignored -> {}));
    }

    <T> void show(CompletionStage<Result<T>> stage, Consumer<T> success) {
        show(stage, () -> true, success);
    }

    <T> void show(CompletionStage<Result<T>> stage, BooleanSupplier current, Consumer<T> success) {
        stage.whenCompleteAsync((result, error) -> {
            if (closed || !current.getAsBoolean()) return;
            if (error != null || result == null) message.setText("操作未能核实，请重新读取");
            else if (result.status() != Status.OK) message.setText(result.problem().message());
            else success.accept(result.value());
        }, studio::runLater);
    }

    void busy(boolean value) {
        busy = value;
        body.setDisable(value);
        actions.setDisable(value);
    }

    void confirm(String title, String prompt, Runnable confirmed) {
        if (busy || closed) return;
        busy(true);
        studio.host.confirm(title, prompt).whenCompleteAsync((answer, error) -> {
            if (closed) return;
            busy(false);
            if (error == null && answer != null && Boolean.TRUE.equals(answer.value())) confirmed.run();
        }, studio::runLater);
    }

    @Override public Location location() { return at; }
    @Override public Node content() { return root; }
    @Override public void activate(Location target) {
        if (!at.session().equals(target.session()) || target.view() != at.view()
                || !Objects.equals(at.exact(), target.exact()) || !Objects.equals(at.task(), target.task())
                || !Objects.equals(at.candidate(), target.candidate()) || !Objects.equals(at.step(), target.step())
                || !Objects.equals(at.plan(), target.plan())) throw new IllegalArgumentException("工作区定位不匹配");
    }
    @Override public void deactivate() {}
    @Override public boolean dirty() { return false; }
    @Override public Set<TabAction> enabled() { return Set.of(); }
    @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
        return completedFuture(new Result<>(Status.FAILED, null, new Problem(Code.INVALID_ARGUMENT,
                "当前视图不支持此操作", null, UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null)));
    }
    @Override public CompletionStage<Result<Leave>> requestLeave() {
        if (busy) message.setText("正在处理，请在完成后关闭");
        return completedFuture(new Result<>(Status.OK, busy ? Leave.CANCEL : dirty() ? Leave.DISCARD : Leave.CLEAN, null));
    }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        return completedFuture(new Result<>(Status.OK, Unit.DONE, null));
    }
    @Override public void close() { closed = true; }
}
