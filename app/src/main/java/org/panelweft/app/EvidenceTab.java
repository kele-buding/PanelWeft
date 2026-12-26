package org.panelweft.app;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;
import org.panelweft.ui.*;

abstract class EvidenceTab implements WorkspaceTab {
    final ProjectRuntime runtime;
    final FxWorkbench host;
    final Session session;
    final Ref exact;
    final BorderPane root = new BorderPane();
    final Label heading = StartViews.label("", "evidence-title");
    final Label status = StartViews.label("", "muted");
    final Map<Ref, Caption> labels = new HashMap<>();
    private Location location;
    private long revision;
    private boolean closed;
    private ReceiptDelivery delivery;
    private final Button retry = new Button();
    private Consumer<Result<Receipt>> feedback;

    EvidenceTab(ProjectRuntime runtime, FxWorkbench host, Location location) {
        this.runtime = runtime;
        this.host = host;
        this.session = location.session();
        this.exact = location.exact();
        this.location = location;
        root.getStyleClass().add("evidence");
        retry.setVisible(false);
        retry.managedProperty().bind(retry.visibleProperty());
        root.setBottom(new HBox(12, status, retry));
    }

    final Query query() { return new Query(session, UUID.randomUUID()); }
    final Window first() { return new Window(query(), 0, 40, null); }
    final Window next(Batch<?> batch) {
        return batch.nextOffset() == null ? null : new Window(batch.query(), batch.nextOffset(), 40, batch.revision());
    }

    final boolean alive() { return !closed && runtime.session().equals(Optional.of(session)); }
    final long begin() { status.setText("正在读取…"); return ++revision; }

    final <T> void load(long request, CompletionStage<Result<T>> source, Consumer<T> accept) {
        source.whenCompleteAsync((result, error) -> {
            if (!alive() || request != revision) return;
            if (error != null || result.status() != Status.OK) {
                status.setText(error == null ? Feedback.describe(result.problem().code()) : "读取失败，请刷新");
                return;
            }
            accept.accept(result.value());
        }, Platform::runLater);
    }

    final void captions(long request, Set<Ref> refs, Runnable render) {
        load(request, runtime.display().captions(query(), refs), rows -> {
            labels.putAll(rows);
            render.run();
        });
    }

    final String name(Ref ref) {
        if (ref == null) return "无法定位";
        var info = labels.get(ref);
        if (info == null) return "版本缺失 · " + ref.version().value().toString().substring(0, 6);
        return info.name() + " V" + info.number() + (info.active() ? "" : "（停用）");
    }

    static Set<Ref> references(List<Trace> traces) {
        var refs = new HashSet<Ref>();
        for (var trace : traces) for (var edge : trace.path()) {
            refs.add(edge.output());
            refs.add(edge.link().input());
            if (edge.currentInput() != null) refs.add(edge.currentInput());
        }
        return refs;
    }

    final String path(Trace trace, Direction direction) {
        var edges = direction == Direction.INPUTS ? trace.path() : trace.path().reversed();
        if (edges.isEmpty()) return "原件";
        StringBuilder text = new StringBuilder(name(edges.getFirst().output()));
        for (var edge : edges) {
            text.append("  · ").append(EvidenceViews.position(edge.link().position())).append(" → ")
                    .append(name(edge.link().input()));
        }
        return text.toString();
    }

    final void open(View view, Ref ref) {
        host.open(EvidenceViews.at(view, session, ref)).thenAccept(result -> {
            if (result.status() != Status.OK) host.notifyUser("对应编辑器尚未接入，请保留当前标签页", Optional.empty());
        });
    }

    static Button button(String name, Runnable action) {
        var button = new Button(name);
        button.setOnAction(e -> action.run());
        return button;
    }

    static <T> TableColumn<T, String> column(String header, double width, Function<T, String> value) {
        var column = new TableColumn<T, String>(header);
        column.setPrefWidth(width);
        column.setCellValueFactory(row -> new ReadOnlyStringWrapper(value.apply(row.getValue())));
        column.setSortable(false);
        return column;
    }

    final void commit(Action action, Function<Write, CompletionStage<Result<Receipt>>> command,
                      Consumer<Result<Receipt>> feedback) {
        if (delivery != null || !alive()) return;
        this.feedback = feedback;
        var w = new Write(session, new OperationId(UUID.randomUUID()), null, null, null);
        var key = new OpKey(session.project(), action, w.id());
        delivery = new ReceiptDelivery(Optional.of(session), key, runtime.projects(), runtime.commands(),
                Platform::runLater, this::alive);
        status.setText("正在提交…");
        receive(delivery.submit(() -> command.apply(w)));
    }

    private void receive(CompletionStage<Optional<Result<Receipt>>> operation) {
        retry.setVisible(false);
        operation.thenAcceptAsync(answer -> {
            if (!alive()) return;
            if (answer.isEmpty()) {
                status.setText("结果待核对，请保留原始输入");
                retry.setText("核对原操作");
                retry.setOnAction(e -> receive(delivery.lookup()));
                retry.setVisible(true);
            } else deliver();
        }, Platform::runLater);
    }

    private void deliver() {
        retry.setVisible(false);
        delivery.deliver(result -> {
            status.setText(result.status() == Status.OK ? "已提交" : Feedback.describe(result.problem().code()));
            feedback.accept(result);
        }).thenAcceptAsync(ok -> {
            if (!alive()) return;
            if (ok) {
                delivery = null;
                feedback = null;
                host.refreshPending();
            } else {
                status.setText("结果已显示，确认交付失败");
                retry.setText("重试确认");
                retry.setOnAction(e -> deliver());
                retry.setVisible(true);
            }
        }, Platform::runLater);
    }

    abstract void refresh();
    @Override public Location location() { return location; }
    @Override public Node content() { return root; }
    @Override public void activate(Location target) {
        location = target;
        if (delivery == null) refresh();
    }
    @Override public void deactivate() {}
    @Override public boolean dirty() { return delivery != null; }
    @Override public Set<TabAction> enabled() { return Set.of(); }
    @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
        return FxWorkbench.failure(Code.STATE_CONFLICT, "请使用选中项的操作");
    }
    @Override public CompletionStage<Result<Leave>> requestLeave() {
        return FxWorkbench.success(dirty() ? Leave.CANCEL : Leave.CLEAN);
    }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        return dirty() ? FxWorkbench.failure(Code.STATE_CONFLICT, "请先核对操作") : FxWorkbench.success(Unit.DONE);
    }
    @Override public void close() { closed = true; revision++; labels.clear(); }
}
