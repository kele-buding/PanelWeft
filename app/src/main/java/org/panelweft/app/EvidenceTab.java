package org.panelweft.app;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyBooleanProperty;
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
    private boolean closed;
    private final EvidenceDelivery delivery;
    private final ReadOnlyBooleanWrapper busy = new ReadOnlyBooleanWrapper();
    private final Label progress = StartViews.label("", "muted");
    private final Button retry = new Button();

    EvidenceTab(ProjectRuntime runtime, FxWorkbench host, Location location) {
        this.runtime = runtime;
        this.host = host;
        this.session = location.session();
        this.exact = location.exact();
        this.location = location;
        root.getStyleClass().add("evidence");
        delivery = new EvidenceDelivery(session, runtime.projects(), runtime.commands(), Platform::runLater,
                this::alive, this::phaseChanged);
        progress.visibleProperty().bind(busy);
        progress.managedProperty().bind(busy);
        retry.setOnAction(event -> delivery.retry());
        retry.setVisible(false);
        retry.managedProperty().bind(retry.visibleProperty());
        root.setBottom(new HBox(12, status, progress, retry));
    }

    final Query query() { return new Query(session, UUID.randomUUID()); }
    final boolean alive() { return !closed && runtime.session().equals(Optional.of(session)); }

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

    final boolean deliveryBusy() { return delivery.busy(); }
    final ReadOnlyBooleanProperty deliveryBusyProperty() { return busy.getReadOnlyProperty(); }
    void deliveryChanged(boolean busy) {}

    final boolean commit(Action action, Function<Write, CompletionStage<Result<Receipt>>> command,
                         Consumer<Result<Receipt>> feedback) {
        boolean accepted = delivery.submit(action, command, result -> {
            status.setText(result.status() == Status.OK ? "已提交" : Feedback.describe(result.problem().code()));
            feedback.accept(result);
        });
        if (!accepted) status.setText(deliveryBusy() ? "请先完成原操作的核对和交付" : "项目会话已失效");
        return accepted;
    }

    private void phaseChanged(EvidenceDelivery.Phase phase) {
        boolean pending = deliveryBusy();
        progress.setText(switch (phase) {
            case IDLE -> "";
            case SUBMITTING -> "正在提交…";
            case UNKNOWN -> "结果待核对，请保留原始输入";
            case CHECKING -> "正在核对原操作…";
            case ACKNOWLEDGING -> "正在确认交付…";
            case ACK_FAILED -> "确认交付失败，请重试";
        });
        retry.setVisible(phase == EvidenceDelivery.Phase.UNKNOWN || phase == EvidenceDelivery.Phase.ACK_FAILED);
        retry.setText(phase == EvidenceDelivery.Phase.UNKNOWN ? "核对原操作" : "重试确认");
        if (busy.get() != pending) {
            busy.set(pending);
            deliveryChanged(pending);
        }
        if (!pending) host.refreshPending();
    }

    abstract void refresh();
    @Override public Location location() { return location; }
    @Override public Node content() { return root; }
    @Override public void activate(Location target) {
        location = target;
        if (!deliveryBusy()) refresh();
    }
    @Override public void deactivate() {}
    @Override public boolean dirty() { return deliveryBusy(); }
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
    @Override public void close() { closed = true; labels.clear(); }
}
